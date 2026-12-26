# Quicksters (Fabric, Minecraft 26.3)

> Esta é a primeira versão e **ainda não foi compilada nem testada dentro do jogo**. Se algo falhar, mande o erro (log do build ou `latest.log`).

## Gerar o .jar

**Pelo GitHub (não precisa instalar nada)**
1. Crie um repositório e envie todo o conteúdo desta pasta, incluindo a pasta oculta `.github` (o GitHub Desktop envia tudo).
2. Abra a aba **Actions**, escolha a execução "build" e baixe **quicksters-jar**.

**No seu PC**: instale o JDK 25 e rode `gradlew build` (Windows) ou `./gradlew build`. O arquivo sai em `build/libs/`.

## Instalar
Fabric Loader 0.20.1+ e Fabric API para 26.3. Coloque o `.jar` do Quicksters na pasta `mods`. Em multiplayer, o servidor e todos os jogadores precisam do mod.

## Controles (mude em Opções > Controles > Quicksters - Poderes)
| Tecla | Poder | Como usar |
|---|---|---|
| R | Super velocidade | toque liga/desliga; segure + scroll muda o nível (0 a 10) |
| V | Vibração molecular | toque liga/desliga; segure + scroll muda o nível (0 a 4) |
| H | Quickmind | toque |
| J | Voltar no tempo | toque; corra para frente = volta, para trás = avança |

## Como funciona
- **Velocidade:** com a barra cheia, continuar correndo aumenta a velocidade aos poucos, até um teto (perto de 600 km/h) para o jogo não puxar você de volta. Projéteis são esquivados.
- **Vibração:** atravessa paredes (o chão sustenta) e machuca quem você atravessa, cada vez mais rápido. Nível 4: quase invisível, mobs não detectam, blocos atravessados se quebram e quem te bate é arremessado. Blocos inquebráveis continuam sólidos.
- **Quickmind:** o mundo roda a cerca de 3% da velocidade. Com mais jogadores, todos precisam apertar a própria tecla (30 s). Dura 3 minutos; quem pediu pode desligar.
- **Voltar no tempo:** guarda os últimos 60 s, num raio de 80 blocos, na dimensão do primeiro jogador. Itens já apanhados não voltam ao chão. Blocos restaurados podem devolver algo que você já pegou, e redstone pode se comportar de forma estranha: teste num mundo que não seja o seu principal.
