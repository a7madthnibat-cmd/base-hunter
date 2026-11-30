package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.ChunkIterator;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.Chunk;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ModuleExample extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgFilters = settings.createGroup("Filters");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // --- الإعدادات العامة ---
    private final Setting<Integer> maxY = sgGeneral.add(new IntSetting.Builder()
        .name("max-y")
        .description("أعلى ارتفاع للفحص (طبقة الديب سليت تحت الصفر).")
        .defaultValue(0)
        .min(-64)
        .max(64)
        .sliderRange(-64, 64)
        .build()
    );

    private final Setting<Integer> scanInterval = sgGeneral.add(new IntSetting.Builder()
        .name("scan-interval-ticks")
        .description("الوقت بين كل فحص وآخر (40 = ثانيتين) لمنع اللاج.")
        .defaultValue(40)
        .min(10)
        .max(200)
        .sliderRange(10, 200)
        .build()
    );

    private final Setting<Boolean> chatAlerts = sgGeneral.add(new BoolSetting.Builder()
        .name("chat-alerts")
        .description("إرسال تنبيه في الشات عند اكتشاف غرفة بيس جديدة أو تكسير مباشر.")
        .defaultValue(true)
        .build()
    );

    // --- فلاتر البحث ---
    private final Setting<Boolean> detectRooms = sgFilters.add(new BoolSetting.Builder()
        .name("detect-rooms")
        .description("كشف الغرف المربعة (3x3x3) المحفورة بواسطة اللاعبين.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectTunnels = sgFilters.add(new BoolSetting.Builder()
        .name("detect-1x2-tunnels")
        .description("كشف أنفاق التشعيب (1x2) التي تقود إلى البيسات.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectPlayerBlocks = sgFilters.add(new BoolSetting.Builder()
        .name("detect-player-blocks")
        .description("كشف البلوكات التي يضعها اللاعبون لإغلاق أنفاقهم (مثل Cobbled Deepslate والشموع).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectLiveBreaks = sgFilters.add(new BoolSetting.Builder()
        .name("detect-live-breaks")
        .description("لقط أي بلوكة يتم تكسيرها حالياً في المناطق المحيطة بك.")
        .defaultValue(true)
        .build()
    );

    // --- إعدادات الرسم والألوان ---
    private final Setting<Boolean> drawTracers = sgRender.add(new BoolSetting.Builder()
        .name("tracers")
        .description("رسم خطوط من شاشتك إلى أماكن الغرف والتكسير.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> roomColor = sgRender.add(new ColorSetting.Builder()
        .name("room-color")
        .description("لون الغرف المكتشفة (أخضر سماوي).")
        .defaultValue(new SettingColor(0, 255, 180, 120))
        .build()
    );

    private final Setting<SettingColor> tunnelColor = sgRender.add(new ColorSetting.Builder()
        .name("tunnel-color")
        .description("لون أنفاق اللاعبين 1x2 (أصفر).")
        .defaultValue(new SettingColor(255, 220, 0, 80))
        .build()
    );

    private final Setting<SettingColor> placedBlockColor = sgRender.add(new ColorSetting.Builder()
        .name("placed-block-color")
        .description("لون البلوكات الدخيلة الموضوعة من اللاعبين (بنفسجي).")
        .defaultValue(new SettingColor(200, 0, 255, 110))
        .build()
    );

    private final Setting<SettingColor> liveBreakColor = sgRender.add(new ColorSetting.Builder()
        .name("live-break-color")
        .description("لون التكسير المباشر (أحمر).")
        .defaultValue(new SettingColor(255, 0, 0, 160))
        .build()
    );

    // قوائم حفظ الإحداثيات
    private final Set<BlockPos> roomPositions = ConcurrentHashMap.newKeySet();
    private final Set<BlockPos> tunnelPositions = ConcurrentHashMap.newKeySet();
    private final Set<BlockPos> placedBlockPositions = ConcurrentHashMap.newKeySet();
    private final Set<BlockPos> liveBreakPositions = ConcurrentHashMap.newKeySet();
    private final Set<BlockPos> alertedRooms = ConcurrentHashMap.newKeySet();

    private int timer = 0;

    public ModuleExample() {
        super(AddonTemplate.CATEGORY, "base-hunter", "فاحص شامل لكشف البيسات المخفية، الأنفاق، والبلوكات الموضوعة تحت الأرض.");
    }

    @Override
    public void onActivate() {
        roomPositions.clear();
        tunnelPositions.clear();
        placedBlockPositions.clear();
        liveBreakPositions.clear();
        alertedRooms.clear();
        timer = 0;
    }

    // 1. رصد التكسير المباشر عبر حزم السيرفر
    @EventHandler
    private void onReceivePacket(PacketEvent.Receive event) {
        if (!detectLiveBreaks.get() || mc.world == null) return;

        if (event.packet instanceof BlockUpdateS2CPacket packet) {
            BlockPos pos = packet.getPos();
            if (pos.getY() <= maxY.get() && packet.getState().isOf(Blocks.AIR)) {
                if (liveBreakPositions.add(pos.toImmutable()) && chatAlerts.get()) {
                    info("تكسير مباشر تم رصده في: " + pos.toShortString());
                }
            }
        }
    }

    // 2. فحص الشانكات المحيطة بحثاً عن الغرف، الأنفاق، والبلوكات الدخيلة
    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        if (timer++ < scanInterval.get()) return;
        timer = 0;

        roomPositions.clear();
        tunnelPositions.clear();
        placedBlockPositions.clear();

        BlockPos.Mutable mutablePos = new BlockPos.Mutable();
        int bottomY = mc.world.getBottomY() + 2;
        int topY = maxY.get();

        ChunkIterator iterator = new ChunkIterator(false);
        while (iterator.hasNext()) {
            Chunk chunk = iterator.next();
            int startX = chunk.getPos().getStartX();
            int startZ = chunk.getPos().getStartZ();

            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = bottomY; y <= topY; y++) {
                        mutablePos.set(startX + x, y, startZ + z);
                        BlockState state = mc.world.getBlockState(mutablePos);

                        // فحص البلوكات الدخيلة التي يضعها اللاعبون تحت الأرض
                        if (detectPlayerBlocks.get() && isSuspiciousPlayerBlock(state.getBlock())) {
                            placedBlockPositions.add(mutablePos.toImmutable());
                            continue;
                        }

                        // فحص الهواء الناتج عن تكسير اللاعبين (وتجاهل هواء الكهوف الطبيعي CAVE_AIR)
                        if (!state.isOf(Blocks.AIR)) continue;

                        if (detectRooms.get() && isFlatRoom(mutablePos)) {
                            BlockPos immutable = mutablePos.toImmutable();
                            roomPositions.add(immutable);
                            if (chatAlerts.get() && alertedRooms.add(immutable)) {
                                info("تم اكتشاف غرفة بيس محتملة في: " + immutable.toShortString());
                            }
                            y += 3; // تخطي ارتفاع الغرفة لعدم تكرار المربعات فوق بعضها
                        } else if (detectTunnels.get() && is1x2Tunnel(mutablePos)) {
                            tunnelPositions.add(mutablePos.toImmutable());
                        }
                    }
                }
            }
        }
    }

    // البلوكات التي لا تتولد طبيعياً في طبقة الديب سليت ويدل وجودها على مرور لاعب أو وجود بيس
    private boolean isSuspiciousPlayerBlock(Block block) {
        return block == Blocks.COBBLED_DEEPSLATE
            || block == Blocks.COBBLESTONE
            || block == Blocks.TORCH
            || block == Blocks.WALL_TORCH
            || block == Blocks.LANTERN
            || block == Blocks.CRAFTING_TABLE
            || block == Blocks.FURNACE
            || block == Blocks.BLAST_FURNACE
            || block == Blocks.ANVIL
            || block == Blocks.ENCHANTING_TABLE;
    }

    private boolean isPlayerAir(BlockPos pos) {
        return mc.world.getBlockState(pos).isOf(Blocks.AIR);
    }

    private boolean isSolid(BlockPos pos) {
        return mc.world.getBlockState(pos).isSolidBlock(mc.world, pos);
    }

    // التحقق من غرفة 3x3x3 بأرضية مسطحة
    private boolean isFlatRoom(BlockPos center) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!isSolid(center.add(dx, -1, dz))) return false;

                for (int dy = 0; dy <= 2; dy++) {
                    if (!isPlayerAir(center.add(dx, dy, dz))) return false;
                }
            }
        }
        return true;
    }

    // التحقق من نفق لاعب بحجم 1x2
    private boolean is1x2Tunnel(BlockPos bottomPos) {
        BlockPos topPos = bottomPos.up();
        if (!isPlayerAir(topPos)) return false;
        if (!isSolid(bottomPos.down()) || !isSolid(topPos.up())) return false;

        boolean tunnelAlongX = isSolid(bottomPos.north()) && isSolid(bottomPos.south())
                            && isSolid(topPos.north()) && isSolid(topPos.south())
                            && isPlayerAir(bottomPos.east()) && isPlayerAir(bottomPos.west());

        boolean tunnelAlongZ = isSolid(bottomPos.east()) && isSolid(bottomPos.west())
                            && isSolid(topPos.east()) && isSolid(topPos.west())
                            && isPlayerAir(bottomPos.north()) && isPlayerAir(bottomPos.south());

        return tunnelAlongX || tunnelAlongZ;
    }

    // 3. رسم المربعات والخطوط الإرشادية
    @EventHandler
    private void onRender(Render3DEvent event) {
        renderGroup(event, roomPositions, roomColor.get(), true);
        renderGroup(event, tunnelPositions, tunnelColor.get(), false);
        renderGroup(event, placedBlockPositions, placedBlockColor.get(), false);
        renderGroup(event, liveBreakPositions, liveBreakColor.get(), true);
    }

    private void renderGroup(Render3DEvent event, Set<BlockPos> positions, SettingColor color, boolean allowTracer) {
        for (BlockPos pos : positions) {
            event.renderer.box(pos, color, color, ShapeMode.Both, 0);

            if (drawTracers.get() && allowTracer) {
                event.renderer.line(
                    RenderUtils.center.x, RenderUtils.center.y, RenderUtils.center.z,
                    pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                    color
                );
            }
        }
    }
}
