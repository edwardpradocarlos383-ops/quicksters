package br.quicksters.server;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import br.quicksters.net.Payloads;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

/** Grava os últimos 60 segundos e permite percorrê-los para trás e para frente. */
public final class RewindServer {
	private static final int HISTORY = 20 * 60;
	private static final double RADIUS = 80;

	private record Snap(Vec3 pos, float yRot, float xRot, float headYaw, Vec3 velocity, float health, CompoundTag nbt, boolean player) {
	}

	private record BlockChange(BlockPos pos, BlockState before, BlockState after, CompoundTag beforeData) {
	}

	private static final class Frame {
		final Map<UUID, Snap> entities = new HashMap<>();
		final List<BlockChange> blocks = new ArrayList<>();
	}

	private static final ArrayList<Frame> FRAMES = new ArrayList<>();
	private static Frame pending = new Frame();
	private static final Map<UUID, CompoundTag> NBT_CACHE = new HashMap<>();
	/** Entidades removidas pela própria viagem (podem ser recriadas sem duplicar itens). */
	private static final Set<UUID> REMOVED = new HashSet<>();
	private static final Set<UUID> RECREATED = new HashSet<>();

	private static ServerLevel level;
	private static UUID traveler;
	private static double cursor;
	private static int index;
	private static Vec3 lastPos;
	private static boolean applying;
	private static boolean wasFrozen;
	private static long clockOffset;
	private static int sinceRecord;

	private RewindServer() {
	}

	public static boolean active() {
		return traveler != null;
	}

	public static void press(MinecraftServer server, ServerPlayer player) {
		if (traveler != null) {
			if (player.getUUID().equals(traveler)) {
				finish(server);
			}

			return;
		}

		if (QuickmindServer.active()) {
			player.sendOverlayMessage(Component.literal("Desative o Quickmind antes de voltar no tempo."));
			return;
		}

		if (player.level() != level || FRAMES.size() < 40) {
			player.sendOverlayMessage(Component.literal("Ainda não há passado suficiente para voltar."));
			return;
		}

		traveler = player.getUUID();
		cursor = FRAMES.size() - 1;
		index = FRAMES.size() - 1;
		lastPos = player.position();
		clockOffset = 0;
		REMOVED.clear();
		RECREATED.clear();
		wasFrozen = server.tickRateManager().isFrozen();
		server.tickRateManager().setFrozen(true);
		broadcastState(server, 0);
	}

	public static void beforeSetBlock(ServerLevel where, BlockPos pos, BlockState after) {
		if (applying || traveler != null || where != level) {
			return;
		}

		BlockState before = where.getBlockState(pos);

		if (before == after) {
			return;
		}

		BlockEntity blockEntity = where.getBlockEntity(pos);
		CompoundTag data = blockEntity == null ? null : blockEntity.saveWithFullMetadata(where.registryAccess());
		pending.blocks.add(new BlockChange(pos.immutable(), before, after, data));
	}

	public static void tick(MinecraftServer server) {
		if (traveler != null) {
			travel(server);
			return;
		}

		List<ServerPlayer> players = server.getPlayerList().getPlayers();

		if (players.isEmpty()) {
			return;
		}

		// O histórico é da dimensão onde está o primeiro jogador (normalmente o anfitrião).
		ServerLevel current = players.getFirst().level();

		if (current != level) {
			clearHistory();
			level = current;
		}

		if (!server.tickRateManager().runsNormally()) {
			return;
		}

		record();
	}

	private static void record() {
		Frame frame = pending;
		pending = new Frame();
		boolean refresh = ++sinceRecord % 20 == 0;

		for (ServerPlayer player : level.players()) {
			frame.entities.put(player.getUUID(), snap(player, null, true));

			for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(RADIUS), e -> !(e instanceof ServerPlayer) && e.isAlive())) {
				UUID id = entity.getUUID();

				if (frame.entities.containsKey(id)) {
					continue;
				}

				CompoundTag nbt = NBT_CACHE.get(id);

				if (nbt == null || refresh) {
					nbt = save(entity);
					NBT_CACHE.put(id, nbt);
				}

				frame.entities.put(id, snap(entity, nbt, false));
			}
		}

		FRAMES.add(frame);

		if (FRAMES.size() > HISTORY) {
			FRAMES.removeFirst();
		}

		if (sinceRecord % 200 == 0) {
			NBT_CACHE.keySet().retainAll(frame.entities.keySet());
		}
	}

	private static Snap snap(Entity entity, CompoundTag nbt, boolean player) {
		float health = entity instanceof LivingEntity living ? living.getHealth() : 0;
		return new Snap(entity.position(), entity.getYRot(), entity.getXRot(), entity.getYHeadRot(), entity.getDeltaMovement(), health, nbt, player);
	}

	private static CompoundTag save(Entity entity) {
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, entity.registryAccess());
		entity.saveWithoutId(output);
		CompoundTag tag = output.buildResult();
		tag.putString("id", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
		return tag;
	}

	private static void travel(MinecraftServer server) {
		ServerPlayer player = server.getPlayerList().getPlayer(traveler);

		if (player == null || !player.isAlive() || player.level() != level) {
			finish(server);
			return;
		}

		Vec3 pos = player.position();
		Vec3 delta = pos.subtract(lastPos);
		lastPos = pos;
		float yaw = player.getYRot() * (float) (Math.PI / 180);
		// Componente do movimento na direção do olhar: positivo = correndo para frente.
		double forward = -Math.sin(yaw) * delta.x + Math.cos(yaw) * delta.z;
		int direction = 0;

		if (Math.abs(forward) > 0.04) {
			double step = Math.max(-4, Math.min(4, forward * 6));
			cursor = Math.max(0, Math.min(FRAMES.size() - 1, cursor - step));
			direction = step > 0 ? -1 : 1;
		}

		int target = (int) Math.round(cursor);

		if (target != index) {
			int moved = target - index;
			apply(server, target);
			// O sol anda 12x mais rápido para dar para ver o tempo passando no céu.
			long ticks = moved * 12L;
			addClock(server, ticks);
			clockOffset += ticks - moved;
		}

		broadcastState(server, direction);
	}

	private static void apply(MinecraftServer server, int target) {
		applying = true;

		try {
			while (index > target) {
				List<BlockChange> changes = FRAMES.get(index).blocks;

				for (int i = changes.size() - 1; i >= 0; i--) {
					BlockChange change = changes.get(i);
					place(change.pos, change.before, change.beforeData);
				}

				index--;
			}

			while (index < target) {
				index++;

				for (BlockChange change : FRAMES.get(index).blocks) {
					place(change.pos, change.after, null);
				}
			}

			applyEntities(server, FRAMES.get(target));
		} finally {
			applying = false;
		}
	}

	private static void place(BlockPos pos, BlockState state, CompoundTag data) {
		// 2 = avisa os clientes, 16 = não recalcula o formato dos vizinhos.
		level.setBlock(pos, state, 2 | 16);

		if (data != null) {
			BlockEntity blockEntity = level.getBlockEntity(pos);

			if (blockEntity != null) {
				blockEntity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
				blockEntity.setChanged();
			}
		}
	}

	private static void applyEntities(MinecraftServer server, Frame frame) {
		List<Payloads.Pose> poses = new ArrayList<>();
		int age = FRAMES.size() - 1 - index;

		// Some com o que ainda não existia naquele instante.
		List<Entity> remove = new ArrayList<>();

		for (Entity entity : level.getAllEntities()) {
			if (entity instanceof ServerPlayer || frame.entities.containsKey(entity.getUUID())) {
				continue;
			}

			UUID id = entity.getUUID();
			boolean bornLater = entity.tickCount <= age && NBT_CACHE.containsKey(id);

			if (bornLater || RECREATED.contains(id)) {
				remove.add(entity);
			}
		}

		for (Entity entity : remove) {
			REMOVED.add(entity.getUUID());
			RECREATED.remove(entity.getUUID());
			entity.discard();
		}

		for (Map.Entry<UUID, Snap> entry : frame.entities.entrySet()) {
			UUID id = entry.getKey();
			Snap snap = entry.getValue();

			if (id.equals(traveler)) {
				continue;
			}

			Entity entity = snap.player ? server.getPlayerList().getPlayer(id) : level.getEntity(id);

			if (entity == null) {
				// Itens apanhados não voltam ao chão: evitaria duplicar o inventário.
				if (snap.player || snap.nbt == null
						|| snap.nbt.getStringOr("id", "").equals("minecraft:item") && !REMOVED.contains(id)) {
					continue;
				}

				EntityType.create(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), snap.nbt.copy()),
						level, new EntitySpawnRequest(EntitySpawnReason.LOAD, true)).ifPresent(created -> {
							created.snapTo(snap.pos.x, snap.pos.y, snap.pos.z, snap.yRot, snap.xRot);

							if (level.addFreshEntity(created)) {
								RECREATED.add(id);
								REMOVED.remove(id);
							}
						});
				continue;
			}

			if (entity.level() != level) {
				continue;
			}

			if (entity instanceof ServerPlayer other) {
				other.teleportTo(snap.pos.x, snap.pos.y, snap.pos.z);
			} else {
				entity.snapTo(snap.pos.x, snap.pos.y, snap.pos.z, snap.yRot, snap.xRot);
				entity.setYHeadRot(snap.headYaw);

				if (!(entity instanceof ItemEntity)) {
					entity.setDeltaMovement(snap.velocity);
				}

				poses.add(new Payloads.Pose(entity.getId(), snap.pos.x, snap.pos.y, snap.pos.z, snap.yRot, snap.xRot, snap.headYaw));
			}

			if (entity instanceof LivingEntity living && snap.health > 0) {
				living.setHealth(snap.health);
			}
		}

		ServerPowers.broadcast(server, new Payloads.RewindFrame(poses));
	}

	private static void addClock(MinecraftServer server, long ticks) {
		if (level.dimension() == Level.OVERWORLD) {
			server.clockManager().addTicks(level.registryAccess().getOrThrow(WorldClocks.OVERWORLD), (int) ticks);
		}
	}

	private static void finish(MinecraftServer server) {
		if (traveler == null) {
			return;
		}

		// Devolve o relógio ao horário correspondente ao instante escolhido.
		addClock(server, -clockOffset);
		clockOffset = 0;
		traveler = null;
		server.tickRateManager().setFrozen(wasFrozen);

		// O que vinha depois deixa de existir: começa uma nova linha do tempo.
		while (FRAMES.size() > index + 1) {
			FRAMES.removeLast();
		}

		pending = new Frame();
		NBT_CACHE.clear();
		broadcastState(server, 0);
	}

	public static void leave(MinecraftServer server, UUID id) {
		if (id.equals(traveler)) {
			finish(server);
		}
	}

	public static void reset(MinecraftServer server) {
		finish(server);
		clearHistory();
		level = null;
	}

	private static void clearHistory() {
		FRAMES.clear();
		NBT_CACHE.clear();
		pending = new Frame();
	}

	private static void broadcastState(MinecraftServer server, int direction) {
		float position = FRAMES.size() <= 1 ? 1F : (float) (cursor / (FRAMES.size() - 1));

		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			ServerPowers.send(player, new Payloads.Rewind(traveler != null, player.getUUID().equals(traveler), direction, position));
		}
	}
}
