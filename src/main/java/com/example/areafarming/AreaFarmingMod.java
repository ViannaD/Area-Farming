package com.example.areafarming;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Area Farming
 *
 * 1) Ao colher uma plantacao madura (trigo, cenoura, batata, beterraba),
 *    replanta automaticamente com sementes do inventario do jogador - nao
 *    so no bloco colhido, mas numa area grande ao redor (50x50).
 * 2) Ao plantar sementes manualmente (clique direito em terra arada), tambem
 *    planta na mesma area grande ao redor do ponto clicado.
 * 3) "Cura" contra agua: toda posicao que o mod planta fica sendo vigiada.
 *    Se a agua destruir a plantacao ali, o mod guarda isso na memoria e,
 *    assim que a agua sumir daquele lugar (e a terra arada continuar la),
 *    replanta sozinho - de graca, sem gastar sementes, ja que e so
 *    restaurando o que foi destruido, nao uma plantacao nova.
 *
 * Mod puramente server-side (sem bloco, sem renderizacao, sem NBT customizado)
 * usando apenas eventos padrao do Fabric API.
 */
public class AreaFarmingMod implements ModInitializer {

	public static final String MOD_ID = "areafarming";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	/** Tamanho do lado da area quadrada de plantio/replantio. 50 = area 50x50. */
	public static final int AREA_SIZE = 50;

	/** A cada quantos ticks o mod verifica se alguma plantacao "afogada" ja pode ser restaurada. 40 ticks = 2s. */
	public static final int FLOOD_CHECK_INTERVAL = 40;

	/** Limite de posicoes vigiadas por dimensao, so para nao crescer sem controle num servidor com farms enormes. */
	public static final int MAX_TRACKED_PLOTS_PER_LEVEL = 50_000;

	private record CropInfo(Property<Integer> ageProperty, int maxAge) {
	}

	private static final Map<Block, CropInfo> CROP_INFO = Map.of(
			Blocks.WHEAT, new CropInfo(BlockStateProperties.AGE_7, 7),
			Blocks.CARROTS, new CropInfo(BlockStateProperties.AGE_7, 7),
			Blocks.POTATOES, new CropInfo(BlockStateProperties.AGE_7, 7),
			Blocks.BEETROOTS, new CropInfo(BlockStateProperties.AGE_3, 3)
	);

	private enum PlotState { GROWING, FLOODED }

	private static final class TrackedPlot {
		final Block cropBlock;
		PlotState state;

		TrackedPlot(Block cropBlock, PlotState state) {
			this.cropBlock = cropBlock;
			this.state = state;
		}
	}

	/** Posicoes plantadas pelo mod, vigiadas contra destruicao por agua. Chave externa = dimensao. */
	private static final Map<ServerLevel, Map<BlockPos, TrackedPlot>> TRACKED = new HashMap<>();

	private int tickCounter = 0;

	@Override
	public void onInitialize() {
		LOGGER.info("[Area Farming] Replantio automatico, plantio em area ({}x{}) e protecao contra agua ativados.",
				AREA_SIZE, AREA_SIZE);

		// ---- Replantio automatico ao colher ----
		PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
			if (level.isClientSide()) {
				return;
			}
			CropInfo info = CROP_INFO.get(state.getBlock());
			if (info == null) {
				return;
			}
			if (state.getValue(info.ageProperty()) < info.maxAge()) {
				return; // so replanta automaticamente se a planta colhida estava madura
			}
			// Segurando shift: so replanta o bloco colhido, sem cobrir a area ao redor.
			int size = player.isShiftKeyDown() ? 1 : AREA_SIZE;
			plantArea((ServerLevel) level, pos, player, state.getBlock(), true, size);
		});

		// ---- Plantio manual em area ----
		UseBlockCallback.EVENT.register((player, level, hand, hitResult) -> {
			if (level.isClientSide()) {
				return InteractionResult.PASS;
			}
			ItemStack stack = player.getItemInHand(hand);
			if (!(stack.getItem() instanceof BlockItem blockItem) || !(blockItem.getBlock() instanceof CropBlock)) {
				return InteractionResult.PASS;
			}
			BlockPos clickedPos = hitResult.getBlockPos();
			BlockState clickedState = level.getBlockState(clickedPos);
			if (!(clickedState.getBlock() instanceof FarmBlock)) {
				return InteractionResult.PASS;
			}
			// Deixa o vanilla plantar normalmente o bloco central (a propria
			// interacao original do jogador); nos plantamos a area ao redor (a
			// nao ser que o jogador esteja segurando shift, ai plantamos so o
			// bloco individual mesmo) e passamos a vigiar o bloco central
			// contra agua de qualquer jeito.
			BlockPos plantCenter = clickedPos.above();
			trackPlot((ServerLevel) level, plantCenter, blockItem.getBlock());
			if (!player.isShiftKeyDown()) {
				plantArea((ServerLevel) level, plantCenter, player, blockItem.getBlock(), false, AREA_SIZE);
			}
			return InteractionResult.PASS;
		});

		// ---- Verificacao periodica: plantacoes "afogadas" que podem ser restauradas ----
		ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
	}

	private void onServerTick(MinecraftServer server) {
		tickCounter++;
		if (tickCounter < FLOOD_CHECK_INTERVAL) {
			return;
		}
		tickCounter = 0;

		for (ServerLevel level : server.getAllLevels()) {
			Map<BlockPos, TrackedPlot> plots = TRACKED.get(level);
			if (plots == null || plots.isEmpty()) {
				continue;
			}
			Iterator<Map.Entry<BlockPos, TrackedPlot>> it = plots.entrySet().iterator();
			while (it.hasNext()) {
				Map.Entry<BlockPos, TrackedPlot> entry = it.next();
				BlockPos pos = entry.getKey();
				TrackedPlot plot = entry.getValue();

				if (!level.isLoaded(pos)) {
					continue; // nao forca carregamento de chunk so para checar
				}

				BlockState state = level.getBlockState(pos);

				if (state.is(plot.cropBlock)) {
					plot.state = PlotState.GROWING;
					continue;
				}

				boolean isWater = !state.getFluidState().isEmpty() && state.getFluidState().is(FluidTags.WATER);

				if (isWater) {
					plot.state = PlotState.FLOODED;
					continue;
				}

				if (plot.state == PlotState.FLOODED) {
					// A agua sumiu! Tenta restaurar a plantacao, de graca (nao e
					// uma plantacao nova, e so consertando o que a agua destruiu).
					BlockPos below = pos.below();
					boolean farmlandOk = level.getBlockState(below).getBlock() instanceof FarmBlock;
					BlockState here = level.getBlockState(pos);
					boolean spaceFree = here.isAir() || here.canBeReplaced();

					if (farmlandOk && spaceFree) {
						level.setBlockAndUpdate(pos, plot.cropBlock.defaultBlockState());
						plot.state = PlotState.GROWING;
					} else {
						it.remove(); // terra arada tambem sumiu, desiste desse ponto
					}
				} else {
					// Sumiu sem ter passado por "afogada" (jogador colheu sem usar
					// nosso evento, quebrou a terra, outro mod mexeu, etc.) - para
					// de vigiar esse ponto para nao interferir com mudancas manuais.
					it.remove();
				}
			}
		}
	}

	private static void trackPlot(ServerLevel level, BlockPos pos, Block cropBlock) {
		Map<BlockPos, TrackedPlot> plots = TRACKED.computeIfAbsent(level, l -> new HashMap<>());
		if (plots.size() >= MAX_TRACKED_PLOTS_PER_LEVEL) {
			return;
		}
		plots.put(pos.immutable(), new TrackedPlot(cropBlock, PlotState.GROWING));
	}

	/**
	 * Planta cropBlock numa area quadrada areaSize x areaSize centrada em
	 * center, gastando sementes do inventario do jogador. So planta em
	 * posicoes com terra arada (FarmBlock) embaixo e espaco livre/substituivel
	 * em cima. Toda posicao plantada passa a ser vigiada contra agua.
	 *
	 * @param includeCenter se true, tambem tenta plantar na propria posicao
	 *                       central (usado no replantio apos colheita, onde o
	 *                       bloco central acabou de ficar vazio). Se false, a
	 *                       posicao central e pulada (usado no plantio manual,
	 *                       onde o vanilla ja cuida sozinho do bloco central).
	 * @param areaSize       lado do quadrado de plantio. Use 1 para plantar so
	 *                       a posicao central (plantio individual, sem area -
	 *                       usado quando o jogador segura shift).
	 */
	private static void plantArea(ServerLevel level, BlockPos center, Player player, Block cropBlock,
			boolean includeCenter, int areaSize) {
		Item seedItem = cropBlock.asItem();
		SeedSupply seeds = new SeedSupply(player, seedItem);

		int half = areaSize / 2;
		for (int dx = -half; dx < areaSize - half; dx++) {
			for (int dz = -half; dz < areaSize - half; dz++) {
				if (dx == 0 && dz == 0 && !includeCenter) {
					continue;
				}
				BlockPos pos = center.offset(dx, 0, dz);
				BlockPos below = pos.below();

				if (!level.isLoaded(pos)) {
					continue;
				}
				if (!(level.getBlockState(below).getBlock() instanceof FarmBlock)) {
					continue; // so planta sobre terra arada
				}
				BlockState here = level.getBlockState(pos);
				if (!here.isAir() && !here.canBeReplaced()) {
					continue; // ja tem algo ali (outra planta, bloco solido, etc.)
				}
				if (!seeds.take()) {
					continue; // sem mais sementes no inventario, pula essa posicao
				}
				level.setBlockAndUpdate(pos, cropBlock.defaultBlockState());
				trackPlot(level, pos, cropBlock);
			}
		}
	}

	/** Consome sementes do inventario do jogador de forma eficiente (sem re-escanear tudo a cada chamada). */
	private static final class SeedSupply {
		private final Inventory inventory;
		private final Item seedItem;
		private final boolean creative;
		private int nextSlotToCheck = 0;

		SeedSupply(Player player, Item seedItem) {
			this.inventory = player.getInventory();
			this.seedItem = seedItem;
			this.creative = player.getAbilities().instabuild;
		}

		boolean take() {
			if (creative) {
				return true;
			}
			int size = inventory.getContainerSize();
			for (int i = nextSlotToCheck; i < size; i++) {
				ItemStack stack = inventory.getItem(i);
				if (!stack.isEmpty() && stack.is(seedItem)) {
					stack.shrink(1);
					nextSlotToCheck = i; // proxima busca comeca daqui, nao do zero
					return true;
				}
			}
			return false;
		}
	}
}
