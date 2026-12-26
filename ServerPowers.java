package br.quicksters.server;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import br.quicksters.Quicksters;
import br.quicksters.net.Payloads;
import br.quicksters.power.PowerState;
import br.quicksters.power.Powers;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Lógica principal dos poderes no servidor. */
public final class ServerPowers {
	/** Multiplicador extra de velocidade por nível da barra (0 a 10). */
	private static final float[] SPEED_TABLE = {0F, 0.5F, 1.0F, 1.7F, 2.5F, 3.5F, 4.5F, 6.0F, 7.5F, 9.5F, 12.0F};
	/** Intervalo (ticks) e dano do atrito molecular por nível de vibração. */
	private static final int[] DAMAGE_PERIOD = {0, 10, 6, 3, 2};
	private static final float[] DAMAGE = {0F, 1.0F, 1.0F, 1.5F, 2.0F};

	private static final Map<UUID, Vec3> LAST_POS = new HashMap<>();
	/** Último nível usado, para o toque na tecla religar. Índice: [velocidade, vibração]. */
	private static final Map<UUID, int[]> LAST_LEVEL = new HashMap<>();
	private static final Map<UUID, Long> LAST_DODGE = new HashMap<>();
	private static final String EFFECT = "fx";
	private static int ticks;
	private static int effectIdle;

	private ServerPowers() {
	}

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(Payloads.Input.TYPE, (payload, context) -> input(context.player(), payload));
		ServerTickEvents.END_SERVER_TICK.register(ServerPowers::tick);

		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			// Limpa um efeito de tela que tenha ficado salvo no jogador.
			handler.player.removePostEffect(Quicksters.id(EFFECT));
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			UUID id = handler.player.getUUID();
			clearAttributes(handler.player);
			Powers.SERVER.remove(id);
			LAST_POS.remove(id);
			QuickmindServer.leave(server, id);
			RewindServer.leave(server, id);
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			QuickmindServer.stop(server);
			RewindServer.reset(server);
			Powers.SERVER.clear();
			LAST_POS.clear();
			LAST_DODGE.clear();
		});

		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
			if (!(entity instanceof ServerPlayer player)) {
				return true;
			}

			PowerState state = Powers.get(player);

			if (source.getDirectEntity() instanceof Projectile projectile) {
				if (state.phasing()) {
					return false;
				}

				if (state.speed > 0) {
					dodge(player, projectile);
					return false;
				}
			}

			// Nível 4: quem encostar é arremessado.
			if (state.vibration >= PowerState.MAX_VIBRATION && source.getEntity() instanceof LivingEntity attacker && attacker != player) {
				repel(player, attacker);
			}

			return true;
		});
	}

	private static void input(ServerPlayer player, Payloads.Input input) {
		if (player.isSpectator() || !player.isAlive()) {
			return;
		}

		MinecraftServer server = player.level().getServer();

		switch (input.power()) {
			case Powers.SPEED, Powers.VIBRATE -> adjust(player, input.power(), Integer.signum(input.delta()));
			case Powers.QUICKMIND -> QuickmindServer.press(server, player);
			case Powers.REWIND -> RewindServer.press(server, player);
			default -> {
			}
		}
	}

	private static void adjust(ServerPlayer player, int power, int delta) {
		PowerState state = Powers.SERVER.computeIfAbsent(player.getUUID(), k -> new PowerState());
		int[] last = LAST_LEVEL.computeIfAbsent(player.getUUID(), k -> new int[] {3, 1});
		boolean speed = power == Powers.SPEED;
		int current = speed ? state.speed : state.vibration;
		int max = speed ? PowerState.MAX_SPEED : PowerState.MAX_VIBRATION;
		int next;

		if (delta == 0) {
			next = current > 0 ? 0 : last[power];
		} else {
			next = Math.max(0, Math.min(max, current + delta));
		}

		if (next > 0) {
			last[power] = next;
		}

		if (speed) {
			state.speed = next;

			if (next < PowerState.MAX_SPEED) {
				state.overdrive = 0;
			}

			applyAttributes(player, state);
		} else {
			if (next == 0 && state.vibration > 0) {
				state.lingering = insideBlock(player);
			} else if (next > 0) {
				state.lingering = false;
			}

			state.vibration = next;
		}

		sync(player.level().getServer(), player, state);
	}

	private static void tick(MinecraftServer server) {
		ticks++;
		QuickmindServer.tick(server);
		RewindServer.tick(server);

		boolean anyEffect = QuickmindServer.active() || RewindServer.active();

		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			PowerState state = Powers.SERVER.get(player.getUUID());

			if (state == null) {
				continue;
			}

			if (!player.isAlive() || player.isSpectator()) {
				clearAttributes(player);
				state.speed = 0;
				state.vibration = 0;
				state.lingering = false;
				state.overdrive = 0;
				sync(server, player, state);
				Powers.SERVER.remove(player.getUUID());
				continue;
			}

			Vec3 pos = player.position();
			Vec3 previous = LAST_POS.put(player.getUUID(), pos);
			double moved = previous == null ? 0 : Math.hypot(pos.x - previous.x, pos.z - previous.z);

			if (state.speed > 0) {
				anyEffect = true;
				tickOverdrive(player, state, moved);
			}

			if (state.lingering && !insideBlock(player)) {
				state.lingering = false;
				sync(server, player, state);
			}

			if (state.vibration > 0) {
				anyEffect = true;
				tickVibration(player, state);
			}

			// Reenvia de tempos em tempos para quem entrou depois.
			if (ticks % 20 == 0 && !state.idle()) {
				sync(server, player, state);
			}
		}

		updateScreenEffect(server, anyEffect);
	}

	/** Mantém o shader do mod ligado só enquanto há algo para mostrar. */
	private static void updateScreenEffect(MinecraftServer server, boolean anyEffect) {
		effectIdle = anyEffect ? 0 : effectIdle + 1;

		if (ticks % 5 != 0) {
			return;
		}

		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			boolean has = player.getPostEffects().contains(Quicksters.id(EFFECT));

			if (effectIdle < 60 && !has) {
				player.addPostEffect(Quicksters.id(EFFECT));
			} else if (effectIdle >= 60 && has) {
				player.removePostEffect(Quicksters.id(EFFECT));
			}
		}
	}

	private static void tickOverdrive(ServerPlayer player, PowerState state, double moved) {
		float before = state.overdrive;

		if (state.speed == PowerState.MAX_SPEED && moved > 0.8) {
			// Com a barra cheia, continuar correndo acelera aos poucos.
			state.overdrive = Math.min(PowerState.MAX_OVERDRIVE, state.overdrive + 0.05F);
		} else if (moved < 0.2) {
			state.overdrive = Math.max(0, state.overdrive - 0.6F);
		}

		if (before != state.overdrive && (ticks % 4 == 0 || state.overdrive == 0)) {
			applyAttributes(player, state);
			sync(player.level().getServer(), player, state);
		}
	}

	private static void applyAttributes(ServerPlayer player, PowerState state) {
		if (state.speed <= 0) {
			clearAttributes(player);
			return;
		}

		float bonus = SPEED_TABLE[state.speed] + state.overdrive;
		set(player, Attributes.MOVEMENT_SPEED, "speed", bonus, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
		set(player, Attributes.STEP_HEIGHT, "step", 0.65, AttributeModifier.Operation.ADD_VALUE);
		set(player, Attributes.SAFE_FALL_DISTANCE, "fall", 2.0 + state.speed * 2.0, AttributeModifier.Operation.ADD_VALUE);
		set(player, Attributes.ATTACK_SPEED, "attack", state.speed * 0.2, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
		set(player, Attributes.BLOCK_BREAK_SPEED, "mining", state.speed * 0.25, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
	}

	private static void clearAttributes(ServerPlayer player) {
		remove(player, Attributes.MOVEMENT_SPEED, "speed");
		remove(player, Attributes.STEP_HEIGHT, "step");
		remove(player, Attributes.SAFE_FALL_DISTANCE, "fall");
		remove(player, Attributes.ATTACK_SPEED, "attack");
		remove(player, Attributes.BLOCK_BREAK_SPEED, "mining");
	}

	private static void set(ServerPlayer player, Holder<Attribute> attribute, String name, double amount, AttributeModifier.Operation operation) {
		AttributeInstance instance = player.getAttribute(attribute);

		if (instance != null) {
			instance.addOrUpdateTransientModifier(new AttributeModifier(Quicksters.id(name), amount, operation));
		}
	}

	private static void remove(ServerPlayer player, Holder<Attribute> attribute, String name) {
		AttributeInstance instance = player.getAttribute(attribute);

		if (instance != null) {
			instance.removeModifier(Quicksters.id(name));
		}
	}

	private static boolean insideBlock(ServerPlayer player) {
		ServerLevel level = player.level();
		AABB box = player.getBoundingBox().deflate(0.05);
		box = new AABB(box.minX, box.minY + 0.1, box.minZ, box.maxX, box.maxY, box.maxZ);

		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			BlockState state = level.getBlockState(pos);

			// getCollisionShape sem entidade = formato real do bloco.
			if (!state.getCollisionShape(level, pos).isEmpty()
					&& state.getCollisionShape(level, pos).bounds().move(pos).intersects(box)) {
				return true;
			}
		}

		return false;
	}

	private static void tickVibration(ServerPlayer player, PowerState state) {
		ServerLevel level = player.level();
		int vib = state.vibration;

		if (ticks % DAMAGE_PERIOD[vib] == 0) {
			List<Entity> touching = level.getEntities(player, player.getBoundingBox().inflate(0.05),
					e -> e instanceof LivingEntity && e.isAlive() && !e.isSpectator());

			for (Entity entity : touching) {
				LivingEntity living = (LivingEntity) entity;

				if (living instanceof ServerPlayer other && Powers.get(other).phasing()) {
					continue;
				}

				living.setInvulnerableTime(0);
				living.hurtServer(level, level.damageSources().playerAttack(player), DAMAGE[vib]);
			}
		}

		if (vib >= PowerState.MAX_VIBRATION) {
			if (player.mayBuild()) {
				shatter(player, level);
			}

			if (ticks % 10 == 0) {
				// Mobs que já perseguiam o jogador o perdem de vista.
				for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(48), e -> e instanceof Mob)) {
					Mob mob = (Mob) entity;

					if (mob.getTarget() == player) {
						mob.setTarget(null);
					}
				}
			}
		}
	}

	/** Nível 4: os blocos atravessados se desfazem na hora. */
	private static void shatter(ServerPlayer player, ServerLevel level) {
		AABB box = player.getBoundingBox().inflate(0.2, 0, 0.2);
		BlockPos from = BlockPos.containing(box.minX, player.getY() + 0.1, box.minZ);
		BlockPos to = BlockPos.containing(box.maxX, box.maxY, box.maxZ);

		for (BlockPos mutable : BlockPos.betweenClosed(from, to)) {
			BlockPos pos = mutable.immutable();
			BlockState state = level.getBlockState(pos);

			if (state.isAir() || state.getCollisionShape(level, pos).isEmpty() || state.getDestroySpeed(level, pos) < 0) {
				continue;
			}

			// O bloco que sustenta o jogador fica.
			if (pos.getY() + state.getCollisionShape(level, pos).bounds().maxY <= player.getY() + 0.1) {
				continue;
			}

			if (level.mayInteract(player, pos)) {
				level.destroyBlock(pos, true, player);
			}
		}
	}

	private static void repel(ServerPlayer player, LivingEntity attacker) {
		Vec3 away = attacker.position().subtract(player.position());
		Vec3 dir = new Vec3(away.x, 0, away.z);
		dir = dir.lengthSqr() < 1.0E-4 ? new Vec3(1, 0, 0) : dir.normalize();
		attacker.push(dir.x * 1.8, 0.55, dir.z * 1.8);

		if (attacker instanceof ServerPlayer other) {
			other.connection.send(new ClientboundSetEntityMotionPacket(other));
		}
	}

	public static void dodge(ServerPlayer player, Projectile projectile) {
		long now = player.level().getServer().getTickCount();
		Long last = LAST_DODGE.get(player.getUUID());

		if (last != null && now - last < 8) {
			return;
		}

		LAST_DODGE.put(player.getUUID(), now);
		Vec3 look = player.getLookAngle();
		Vec3 toProjectile = projectile.position().subtract(player.position());
		// Desvia para o lado oposto ao do projétil.
		float side = look.x * toProjectile.z - look.z * toProjectile.x > 0 ? -1F : 1F;
		broadcast(player.level().getServer(), new Payloads.Dodge(player.getId(), side));
	}

	public static void sync(MinecraftServer server, ServerPlayer player, PowerState state) {
		broadcast(server, new Payloads.State(player.getId(), state.speed, state.overdrive, state.vibration, state.lingering));
	}

	static void broadcast(MinecraftServer server, CustomPacketPayload payload) {
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			send(player, payload);
		}
	}

	static void send(ServerPlayer player, CustomPacketPayload payload) {
		ServerPlayNetworking.send(player, payload);
	}
}
