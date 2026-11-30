package com.example.automlg;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

// Ladder MLG: (1) taruh blok di sebelah titik jatuh, (2) tempel ladder ke sisinya
class LadderMlg {
    private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    private final AutoMlg mod;
    private BlockPos landing;          // blok tempat kaki mendarat
    private Direction wall;            // arah dari landing ke blok penyangga
    private int ladderSlot, blockSlot;
    private int ladderFrom = -1, blockFrom = -1;  // slot inventory asal kalau dipinjam
    private boolean clicked;

    LadderMlg(AutoMlg mod) {
        this.mod = mod;
    }

    boolean pending() {
        return ladderFrom >= 0 || blockFrom >= 0;
    }

    void clear() {
        ladderFrom = -1;
        blockFrom = -1;
    }

    // siapkan item; false kalau tidak memungkinkan
    boolean start(MinecraftClient client, ClientPlayerEntity player, AutoMlg.Impact impact, boolean borrow) {
        if (!plan(client, player, impact)) return false;
        boolean needBlock = !holds(client, landing.offset(wall), wall);
        int limit = borrow ? 36 : 9;

        int ladder = -1;
        int block = -1;
        for (int i = 0; i < limit; i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (ladder < 0 && stack.isOf(Items.LADDER)) ladder = i;
            if (block < 0 && usableBlock(client, stack)) block = i;
        }
        if (ladder < 0 || (needBlock && block < 0)) return false;

        blockSlot = block >= 0 && block < 9 ? block : -1;
        ladderSlot = ladder < 9 ? ladder : -1;
        if (needBlock && blockSlot < 0) {
            blockSlot = freeSlot(player, ladderSlot);
            blockFrom = block;
            mod.swap(client, player, blockFrom, blockSlot);
        }
        if (ladderSlot < 0) {
            ladderSlot = freeSlot(player, needBlock ? blockSlot : -1);
            ladderFrom = ladder;
            mod.swap(client, player, ladderFrom, ladderSlot);
        }
        clicked = false;
        return true;
    }

    // dipanggil tiap tick; false kalau sudah selesai atau batal
    boolean tick(MinecraftClient client, ClientPlayerEntity player, AutoMlg.Impact impact) {
        if (client.currentScreen != null || player.isOnGround() || player.isTouchingWater()
                || player.isClimbing()) {
            return false;
        }
        // selama belum ada yang ditaruh, titik jatuh masih boleh berubah
        if (!clicked && impact != null) plan(client, player, impact);

        mod.engageLock(player.getY() - landing.getY());
        BlockPos support = landing.offset(wall);
        if (!holds(client, support, wall)) {
            if (blockSlot < 0 || !usableBlock(client, player.getInventory().getStack(blockSlot))) return false;
            // klik sisi atas lantai di bawah blok penyangga
            Vec3d point = new Vec3d(support.getX() + 0.5, support.getY() - 0.01, support.getZ() + 0.5);
            click(client, player, blockSlot, support.down(), Direction.UP, point);
        } else if (!client.world.getBlockState(landing).isOf(Blocks.LADDER)) {
            if (!player.getInventory().getStack(ladderSlot).isOf(Items.LADDER)) return false;
            Direction face = wall.getOpposite();
            Vec3d point = new Vec3d(support.getX() + 0.5 + face.getOffsetX() * 0.49,
                    support.getY() + 0.5, support.getZ() + 0.5 + face.getOffsetZ() * 0.49);
            click(client, player, ladderSlot, support, face, point);
        }
        return true;
    }

    private void click(MinecraftClient client, ClientPlayerEntity player, int slot,
                       BlockPos target, Direction side, Vec3d point) {
        player.getInventory().setSelectedSlot(slot);
        // kamera harus pas begitu target masuk jangkauan
        double height = player.getY() - landing.getY();
        double fallSpeed = Math.max(0.1, -player.getVelocity().y);
        double ticksLeft = Math.max(0, (height - 2.7) / fallSpeed);
        mod.aim(point, ticksLeft);

        Vec3d eye = player.getEyePos();
        Vec3d end = eye.add(player.getRotationVec(1.0f).multiply(player.getBlockInteractionRange()));
        BlockHitResult look = client.world.raycast(new RaycastContext(
                eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player));
        if (look.getType() != HitResult.Type.BLOCK || !look.getBlockPos().equals(target)
                || look.getSide() != side) {
            return;
        }
        client.interactionManager.interactBlock(player, Hand.MAIN_HAND, look);
        player.swingHand(Hand.MAIN_HAND);
        clicked = true;
    }

    // pilih blok pendaratan dan sisi penyangga
    private boolean plan(MinecraftClient client, ClientPlayerEntity player, AutoMlg.Impact impact) {
        BlockPos cell = BlockPos.ofFloored(player.getX(), impact.hit().getPos().y + 0.01, player.getZ());
        if (!client.world.getBlockState(cell).isReplaceable() || !solidFloor(client, cell.down())) return false;

        double inX = player.getX() - cell.getX();
        double inZ = player.getZ() - cell.getZ();
        Direction best = null;
        double bestScore = -1;
        for (Direction side : SIDES) {
            BlockPos support = cell.offset(side);
            boolean exists = holds(client, support, side);
            if (!exists && (!client.world.getBlockState(support).isReplaceable()
                    || !solidFloor(client, support.down()))) {
                continue;
            }
            // jarak pemain ke sisi itu: makin jauh, makin kecil risiko nyangkut di atas blok
            double gap = side == Direction.EAST ? 1 - inX : side == Direction.WEST ? inX
                    : side == Direction.SOUTH ? 1 - inZ : inZ;
            if (!exists && gap <= 0.3) continue;
            double score = gap + (exists ? 10 : 0); // tembok yang sudah ada diutamakan
            if (score > bestScore) {
                bestScore = score;
                best = side;
            }
        }
        if (best == null) return false;
        landing = cell;
        wall = best;
        return true;
    }

    // blok ini bisa ditempeli ladder di sisi yang menghadap landing?
    private boolean holds(MinecraftClient client, BlockPos support, Direction fromLanding) {
        return client.world.getBlockState(support)
                .isSideSolidFullSquare(client.world, support, fromLanding.getOpposite());
    }

    private boolean solidFloor(MinecraftClient client, BlockPos pos) {
        BlockState state = client.world.getBlockState(pos);
        // peti dan sejenisnya dilewati supaya tidak kebuka
        return !state.hasBlockEntity() && state.isSideSolidFullSquare(client.world, pos, Direction.UP);
    }

    private boolean usableBlock(MinecraftClient client, ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem item)) return false;
        BlockState state = item.getBlock().getDefaultState();
        return !state.hasBlockEntity() && state.isFullCube(client.world, BlockPos.ORIGIN);
    }

    private int freeSlot(ClientPlayerEntity player, int taken) {
        for (int i = 0; i < 9; i++) {
            if (i != taken && player.getInventory().getStack(i).isEmpty()) return i;
        }
        int selected = player.getInventory().getSelectedSlot();
        return selected != taken ? selected : (selected + 1) % 9;
    }

    // balikin item pinjaman ke slot asal
    void giveBack(MinecraftClient client, ClientPlayerEntity player) {
        if (ladderFrom >= 0) {
            ItemStack stack = player.getInventory().getStack(ladderSlot);
            if (stack.isEmpty() || stack.isOf(Items.LADDER)) mod.swap(client, player, ladderFrom, ladderSlot);
        }
        if (blockFrom >= 0) {
            ItemStack stack = player.getInventory().getStack(blockSlot);
            if (stack.isEmpty() || stack.getItem() instanceof BlockItem) {
                mod.swap(client, player, blockFrom, blockSlot);
            }
        }
        clear();
    }
}
