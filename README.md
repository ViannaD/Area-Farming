# Area Farming (Fabric, Minecraft 1.21.11)

Mod bem mais simples que um bloco customizado (sem bloco novo, sem
renderizacao, sem NBT proprio) - usa so eventos padrao do Fabric API mais
uma verificacao periodica leve, o que o deixa bem mais robusto contra as
mudancas de API da 1.21.11.

## O que faz

1. **Replantio automatico ao colher**: ao colher trigo, cenoura, batata ou
   beterraba **madura**, o mod automaticamente replanta usando as sementes
   do seu inventario - nao so naquele bloco, mas numa area **50x50** ao
   redor (configuravel).
2. **Plantio manual em area**: ao clicar com o botao direito segurando
   sementes numa terra arada, alem do vanilla plantar aquele bloco
   normalmente, o mod planta a area 50x50 ao redor tambem, sempre gastando
   sementes do seu inventario e sempre so em terra arada livre.
3. **Protecao contra agua**: toda posicao que o mod planta fica sendo
   vigiada. Se a agua destruir a plantacao ali, o mod detecta isso (agua no
   lugar onde devia ter planta) e guarda essa posicao na memoria. Assim que
   a agua sumir dali (e a terra arada continuar intacta embaixo), a
   plantacao e restaurada sozinha - **de graca**, sem gastar sementes, ja
   que e so consertando o que foi destruido, nao uma plantacao nova.
4. **Shift = plantio individual**: segurando shift (agachado) ao colher ou
   plantar, o mod age so no bloco unico, sem cobrir a area ao redor - como
   no vanilla normal.

Sem GUI, sem bloco novo - e tudo automatico assim que voce instala o mod.

## Ajustando o tamanho da area

Em `AreaFarmingMod.java`:
```java
public static final int AREA_SIZE = 50; // lado do quadrado: 50 = area 50x50
```

⚠️ **Sobre performance**: 50x50 = 2500 posicoes verificadas a cada colheita
ou plantio manual. Isso e rapido (leituras de bloco sao baratas), mas em
servidores com varios jogadores plantando/colhendo ao mesmo tempo pode
somar. Se notar travadinhas, reduza esse numero (ex.: 20 ou 30).

## Ajustando a frequencia da checagem contra agua

```java
public static final int FLOOD_CHECK_INTERVAL = 40; // 40 ticks = a cada 2 segundos
```
Aumente para checar com menos frequencia (menos custo de CPU, restauracao
mais lenta) ou diminua para restaurar mais rapido.

## Adicionando mais plantacoes

Hoje cobre trigo, cenoura, batata e beterraba (as que usam terra arada
normal). Para adicionar outras, edite o mapa `CROP_INFO` em
`AreaFarmingMod.java`:
```java
private static final Map<Block, CropInfo> CROP_INFO = Map.of(
    Blocks.WHEAT, new CropInfo(BlockStateProperties.AGE_7, 7),
    Blocks.CARROTS, new CropInfo(BlockStateProperties.AGE_7, 7),
    Blocks.POTATOES, new CropInfo(BlockStateProperties.AGE_7, 7),
    Blocks.BEETROOTS, new CropInfo(BlockStateProperties.AGE_3, 3)
    // adicione mais aqui
);
```
Nether wart e cana-de-acucar/bambu **nao** estao inclusos porque nao usam
terra arada (soul sand e areia/grama, respectivamente) - o mod atual so
verifica `FarmBlock` (terra arada) como solo valido.

## Limitacoes conhecidas

- A lista de posicoes vigiadas contra agua fica **so na memoria** (nao e
  salva no mundo) - reinicia zerada se o servidor reiniciar. Farms que
  ja estavam crescendo normalmente antes do mod ser instalado so passam a
  ser vigiadas depois que voce planta/colhe nelas pelo menos uma vez.
- Tem um limite de 50.000 posicoes vigiadas por dimensao
  (`MAX_TRACKED_PLOTS_PER_LEVEL`) so para nao crescer sem controle em farms
  gigantescas.

## Como compilar

```bash
./gradlew build
```

O `.jar` aparece em `build/libs/area-farming-1.0.0.jar`. Confira sempre a
versao do `fabric_api_version` em `gradle.properties` antes de compilar.

## Como instalar

1. Fabric Loader para 1.21.11.
2. Fabric API compatível com 1.21.11 na pasta `mods`.
3. `area-farming-1.0.0.jar` também na pasta `mods`.

## Por que esse mod deve ser mais facil de compilar

Usa só:
- Eventos do Fabric API (`PlayerBlockBreakEvents`, `UseBlockCallback`,
  `ServerTickEvents`) - interfaces estaveis ha varias versoes.
- Manipulacao basica de blocos/itens/inventario - APIs centrais que nao
  apareceram na lista de mudancas da 1.21.11 que pesquisei.

Ainda assim, é uma versão muito recente, então se algo não compilar, me
manda o log (a parte destacada em vermelho) que eu ajusto.
