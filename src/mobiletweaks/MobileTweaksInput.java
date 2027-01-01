package mobiletweaks;

import arc.Core;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Point2;
import arc.math.geom.Rect;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.Group;
import arc.scene.event.ClickListener;
import arc.scene.event.InputEvent;
import arc.scene.ui.Button;
import arc.scene.ui.ImageButton;
import arc.scene.ui.layout.Table;
import arc.struct.ObjectSet;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.content.Blocks;
import mindustry.content.Fx;
import mindustry.core.World;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Icon;
import mindustry.input.MobileInput;
import mindustry.input.PlaceMode;
import mindustry.type.Category;
import mindustry.ui.fragments.PlacementFragment;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock.ConstructBuild;
import mindustry.world.blocks.defense.Wall;
import mindustry.world.blocks.distribution.Conveyor;
import mindustry.world.blocks.distribution.Duct;
import mindustry.world.blocks.distribution.StackConveyor;
import mindustry.world.blocks.liquid.Conduit;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.storage.CoreBlock;

import static mindustry.Vars.*;

/**
 * 移动端输入扩展。
 *
 * 功能 1：在常态（未选方块、未处于放置/拆除/指挥等模式）下单击一座建筑，
 * 只打开该建筑对应的建造分类菜单，不自动选中方块；
 * 之后在建造菜单中点击对应方块图标即可选中并进入放置模式。
 * 核心（CoreBlock）例外：不拦截，交由原版点击显示核心库存/配置。
 * 双击仍走原版逻辑（例如双击炮台进入控制），第二击时回滚菜单状态。
 *
 * 功能 2：长按拖动摆放传送带类方块（block.conveyorPlacement）时，路径跟随手指形成折线，
 * 每格传送带自动朝向下一格，在转角处自动转向；路径遇到障碍物时按直线分段自动替换为桥。
 *
 * 功能 3：点击移动端的确认（✓）按钮提交选中的建造/拆除计划后，自动退出放置模式或拆除模式。
 *
 * 功能 4：复用原版修复按钮（confirmplace）位置常驻显示，进入自动修复模式后自动重建附近建筑；
 * 禁用原版点击复制按钮切换到重建框选模式（rebuildMode）的逻辑，但保留复制建筑的示意图选择功能。
 *
 * 功能 5：蓝图或待建任务（selectPlans）的拖拽平移改为长按后再拖动，普通按下拖动不再误移动计划。
 */
public class MobileTweaksInput extends MobileInput{
    /** 双击判定窗口（毫秒），需与 Arc GestureDetector 的 tapCountInterval（0.5s）匹配。 */
    private static final float DOUBLE_TAP_WINDOW = 600f;

    /** 最近一次因单击建筑而打开菜单的时间，用于判断是否处于潜在的双击手势中。 */
    private long lastOpenMillis = -1;

    // 单击打开菜单前的界面状态，用于双击时回滚
    private Category previousCategory;
    private boolean previousShown;
    private boolean previousLogicHideHud;
    private boolean previousCategoryChanged;

    // ---------------- 传送带折线拖动状态 ----------------
    /** 当前拖拽形成的折线路径（相邻格子）。 */
    private final Seq<Point2> conveyorPath = new Seq<>();
    /** 是否正在跟踪本次长按拖拽的传送带路径。 */
    private boolean conveyorPathActive;
    /** 本次连线是否为长按已建成传送带自动生成整条升级链，锁定路径不被拖拽改写。 */
    private boolean conveyorChainLocked;
    /** 当前路径主轴：-1 未定，0 水平，1 垂直。 */
    private int conveyorAxis = -1;
    /** 当前主轴段起点的另一轴坐标，用于判断垂直方向是否明显偏离（形成转角）。 */
    private int conveyorAnchorX, conveyorAnchorY;

    // ---------------- 自动修复模式状态 ----------------
    /** 是否处于自动重建附近建筑模式。 */
    private boolean autoRepairMode;
    /** 点击确认/修复按钮时，上一帧按钮是否处于“确认建造”状态（存在待确认计划）。 */
    private boolean lastConfirmHadPlans;
    /** 上次扫描附近可重建建筑的时间。 */
    private long lastRepairScan;
    /** 自动重建扫描间隔（毫秒）。 */
    private static final float REPAIR_SCAN_INTERVAL = 500f;
    private final Rect repairArea = new Rect();
    private final Rect planBounds = new Rect();
    private final Rect planHitTile = new Rect();
    private final Rect planHitBounds = new Rect();
    /** 本次手势是否由“长按蓝图/待建任务”触发，用于吞掉长按后未拖动就松手产生的 tap，避免误删计划。 */
    private boolean planLongPressActive;

    @Override
    public boolean touchDown(int screenX, int screenY, int pointer, KeyCode button){
        boolean wasSelecting = selecting;
        if(pointer == 0) planLongPressActive = false;
        boolean result = super.touchDown(screenX, screenY, pointer, button);

        // 禁用原版“按下未确认计划立刻开始拖拽”的行为：
        // 只有长按计划后（longPress 中）才把 selecting 置为 true，之后 pan() 才平移蓝图/待建任务。
        // 多指按下时若已处于长按拖拽状态，保持 selecting 不被打断。
        selecting = pointer != 0 && wasSelecting;
        return result;
    }

    @Override
    public boolean tap(float x, float y, int count, KeyCode button){
        // 长按计划后松开（未拖动）时 GestureDetector 仍可能回调 tap，这里消费掉以免误删计划
        if(planLongPressActive){
            planLongPressActive = false;
            return false;
        }
        // 1) 常态单击建筑：只打开对应建造分类菜单，不选中方块
        if(count == 1 && isNormalState()){
            Tile cursor = cursorTile(x, y);
            if(cursor != null && !Core.scene.hasMouse(x, y) && tryOpenBuildingMenu(cursor)){
                // 与 MobileInput.tap 单击分支末尾一致：记录双击时可能接管的单位/建筑
                unitTapped = selectedUnit();
                buildingTapped = selectedControlBuild();
                return true;
            }
        }

        // 2) 紧接着的第二击（双击 count >= 2）：回滚刚才的菜单切换，然后交还原版双击逻辑
        //    （双击炮台/单位 = 进入控制；其他情况 = 打开配置/库存等原版行为）
        if(count >= 2 && lastOpenMillis >= 0 && Time.timeSinceMillis(lastOpenMillis) < DOUBLE_TAP_WINDOW){
            lastOpenMillis = -1;
            restoreMenuState();
            return super.tap(x, y, count, button);
        }

        return super.tap(x, y, count, button);
    }

    @Override
    public void buildPlacementUI(Table table){
        super.buildPlacementUI(table);

        // 复用原版修复按钮（confirmplace）的位置：常驻显示，有待确认计划时显示 ✓，否则显示扳手修复按钮
        Button confirm = findButton(table, "confirmplace");
        if(confirm != null){
            ImageButton repairButton = (ImageButton)confirm;

            repairButton.visible(() -> true);
            // 覆盖原版 update 逻辑，自行维护图标/高亮/禁用状态
            repairButton.update(() -> {
                boolean confirmMode = !selectPlans.isEmpty();
                lastConfirmHadPlans = confirmMode;

                repairButton.getStyle().imageUp = confirmMode ? Icon.ok : Icon.wrench;
                repairButton.setChecked(!confirmMode && autoRepairMode);
                repairButton.setDisabled(player == null || player.dead());
            });

            repairButton.addListener(new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    boolean wasConfirm = lastConfirmHadPlans || !selectPlans.isEmpty();
                    // 原版确认逻辑会同步提交/清空 selectPlans；延后一帧再按意图处理
                    Core.app.post(() -> {
                        if(wasConfirm){
                            exitBuildModeAfterConfirm();
                        }else{
                            toggleAutoRepairMode();
                        }
                    });
                }
            });
        }
    }

    private Button findButton(Element root, String name){
        if(root instanceof Button b && name.equals(root.name)) return b;
        if(root instanceof Group g){
            for(Element child : g.getChildren()){
                Button found = findButton(child, name);
                if(found != null) return found;
            }
        }
        return null;
    }

    /** 确认建造/拆除后退出放置模式或拆除模式；不影响蓝图/重建确认。 */
    private void exitBuildModeAfterConfirm(){
        if(schematicMode) return;

        boolean placing = mode == PlaceMode.placing && block != null;
        boolean breaking = mode == PlaceMode.breaking;
        if(!placing && !breaking) return;

        selectPlans.clear();
        mode = PlaceMode.none;
        block = null;
        lastPlaced = null;
        lineMode = false;
        selecting = false;

        conveyorPathActive = false;
        conveyorChainLocked = false;
        conveyorPath.clear();
        conveyorAxis = -1;
    }

    // ---------------- 功能 4：自动修复附近建筑 ----------------

    /** 切换自动修复模式；开启时退出当前放置/蓝图状态并立即扫描一次附近建筑。 */
    private void toggleAutoRepairMode(){
        autoRepairMode = !autoRepairMode;
        if(!autoRepairMode) return;

        selectPlans.clear();
        mode = PlaceMode.none;
        block = null;
        lastPlaced = null;
        lineMode = false;
        schematicMode = false;
        rebuildMode = false;

        conveyorPathActive = false;
        conveyorChainLocked = false;
        conveyorPath.clear();
        conveyorAxis = -1;

        lastRepairScan = Time.millis();
        autoRebuildNearby();
    }

    /**
     * 扫描当前镜头附近区域，自动把可重建的已摧毁建筑/残骸加入单位建造队列。
     * 已在队列中的位置会跳过，避免重复扫描时反复刷新队列顺序。
     */
    private void autoRebuildNearby(){
        if(state.isMenu() || player == null || player.dead() || !player.isBuilder() || world == null) return;

        float halfW = Core.camera.width * 0.5f / tilesize + 4f;
        float halfH = Core.camera.height * 0.5f / tilesize + 4f;
        int cx = World.toTile(Core.camera.position.x);
        int cy = World.toTile(Core.camera.position.y);

        int x1 = Math.max(0, cx - (int)halfW);
        int y1 = Math.max(0, cy - (int)halfH);
        int x2 = Math.min(world.width() - 1, cx + (int)halfW);
        int y2 = Math.min(world.height() - 1, cy + (int)halfH);
        if(x1 > x2 || y1 > y2) return;

        repairArea.set(x1 * tilesize, y1 * tilesize, (x2 - x1 + 1) * tilesize, (y2 - y1 + 1) * tilesize);

        // 1. 玩家队伍中被摧毁建筑的记录（BlockPlan）
        for(var plan : player.team().data().plans){
            Block b = plan.block;
            if(b == null || !b.bounds(plan.x, plan.y, planBounds).overlaps(repairArea)) continue;
            if(hasQueuedPlan(plan.x, plan.y)) continue;

            player.unit().addBuild(new BuildPlan(plan.x, plan.y, plan.rotation, b, plan.config));
        }

        // 2. 残骸建筑（Team.derelict）直接修复重建
        if(state.rules.editor || player.team() == Team.derelict) return;
        for(int x = x1; x <= x2; x++){
            for(int y = y1; y <= y2; y++){
                Tile tile = world.tileBuilding(x, y);
                if(tile == null || tile.build == null) continue;

                Building build = tile.build;
                // 多格建筑只在中心格处理一次
                if(build.team != Team.derelict || build.tileX() != x || build.tileY() != y) continue;
                if(!build.block.unlockedNowHost() || hasQueuedPlan(x, y)) continue;
                if(!Build.validPlace(build.block, player.team(), build.tileX(), build.tileY(), build.rotation)) continue;

                player.unit().addBuild(new BuildPlan(build.tileX(), build.tileY(), build.rotation, build.block, build.config()));
            }
        }
    }

    private boolean hasQueuedPlan(int x, int y){
        for(BuildPlan plan : player.unit().plans()){
            if(plan.x == x && plan.y == y) return true;
        }
        return false;
    }

    @Override
    public boolean longPress(float x, float y){
        // 新的长按手势开始：先禁止旧的折线跟踪，避免 super.longPress 内部调用 updateLine 时混入旧路径
        conveyorPathActive = false;
        conveyorChainLocked = false;
        conveyorPath.clear();
        conveyorAxis = -1;

        // 蓝图预览或待确认的待建任务：长按后进入拖拽平移状态，而不是立即触发原版长按逻辑
        if(canStartPlanDrag(x, y)){
            planLongPressActive = true;
            selecting = true;
            shiftDeltaX = shiftDeltaY = 0f;
            return false;
        }

        // 常态下：开火/手动射击仅对空白地面长按生效；
        // 长按已建成的传送带会优先尝试生成整条传送带的升级蓝图，其他建筑或非空白格直接吞掉长按。
        // 注意：这里不能沿用 isNormalState() 的 hasKeyboard/hasDialog 限制，移动端 HUD 控件可能保留焦点，
        // 会导致长按传送带时被误判为非常态而跳过升级逻辑。
        if(isFreeLongPressState() && !Core.scene.hasMouse(x, y)){
            Tile cursor = cursorTile(x, y);
            if(cursor != null && !isBlankGround(cursor)){
                startBuildingUpgrade(cursor);
                return false;
            }
        }

        boolean result = super.longPress(x, y);

        // 仅对传送带类方块启用折线路径（长按进入 lineMode 后）
        if(lineMode && isPlacing() && block != null && isConveyorLike(block)){
            conveyorPath.clear();
            conveyorPath.add(new Point2(lineStartX, lineStartY));
            conveyorAxis = -1;
            conveyorAnchorX = lineStartX;
            conveyorAnchorY = lineStartY;
            conveyorPathActive = true;

            Tile cursor = cursorTile(x, y);
            if(cursor != null){
                extendConveyorPath(cursor.x, cursor.y);
            }
            rebuildConveyorLine();
        }

        return result;
    }

    /** 当前长按位置是否落在待确认的非拆除计划上（蓝图预览或待建任务）。 */
    private boolean canStartPlanDrag(float x, float y){
        if(state.isMenu() || player == null || player.dead() || locked()) return false;
        if(Core.scene.hasMouse(x, y) || schematicMode || rebuildMode || commandMode || lineMode) return false;
        if(mode == PlaceMode.schematicSelect || mode == PlaceMode.rebuildSelect) return false;

        Tile cursor = cursorTile(x, y);
        if(cursor == null) return false;

        planHitTile.setSize(tilesize).setCenter(cursor.worldx(), cursor.worldy());
        for(BuildPlan plan : selectPlans){
            if(plan.breaking) continue;
            Tile tile = plan.tile();
            if(tile == null) continue;

            planHitBounds.setSize(plan.block.size * tilesize);
            planHitBounds.setCenter(tile.worldx() + plan.block.offset, tile.worldy() + plan.block.offset);
            if(planHitTile.overlaps(planHitBounds)) return true;
        }
        return false;
    }

    @Override
    protected void updateLine(int x1, int y1, int x2, int y2){
        // 自动整条升级链的蓝图已固定，避免长按后手指轻微滑动改写整条升级计划
        if(conveyorChainLocked) return;

        if(conveyorPathActive && lineMode && isPlacing() && block != null && isConveyorLike(block)){
            if(conveyorPath.isEmpty()){
                conveyorPath.add(new Point2(x1, y1));
                conveyorAxis = -1;
                conveyorAnchorX = x1;
                conveyorAnchorY = y1;
            }
            extendConveyorPath(x2, y2);
            rebuildConveyorLine();
            return;
        }

        super.updateLine(x1, y1, x2, y2);
    }

    @Override
    public void update(){
        // 禁用原版“点击复制按钮后进入重建模式（rebuildSelect）并在确认按钮位置切换为修复”的逻辑；
        // 保留 schematicMode 让复制按钮仍可框选并复制建筑，只是修复按钮由 confirmplace 常驻承担，不再响应 rebuildMode。
        if(rebuildMode || mode == PlaceMode.rebuildSelect){
            rebuildMode = false;
            if(mode == PlaceMode.rebuildSelect){
                mode = PlaceMode.none;
            }
        }

        super.update();

        // 退出连线/放置模式后清理拖拽路径
        if(!lineMode || !isPlacing() || block == null || !isConveyorLike(block)){
            conveyorPathActive = false;
            conveyorChainLocked = false;
            conveyorPath.clear();
            conveyorAxis = -1;
        }

        // 自动修复模式：与放置/拆除/蓝图模式冲突时退出，否则定期扫描附近区域
        if(autoRepairMode){
            if(state.isMenu() || player == null || player.dead() || !player.isBuilder()
                || block != null || mode != PlaceMode.none || schematicMode || rebuildMode){
                autoRepairMode = false;
            }else if(Time.timeSinceMillis(lastRepairScan) >= REPAIR_SCAN_INTERVAL){
                lastRepairScan = Time.millis();
                autoRebuildNearby();
            }
        }
    }

    @Override
    public void reset(){
        super.reset();
        lastOpenMillis = -1;
        previousCategoryChanged = false;
        conveyorPathActive = false;
        conveyorChainLocked = false;
        conveyorPath.clear();
        conveyorAxis = -1;
        autoRepairMode = false;
        lastRepairScan = 0;
        lastConfirmHadPlans = false;
        selecting = false;
        shiftDeltaX = shiftDeltaY = 0f;
        planLongPressActive = false;
    }

    /** 是否处于适合“单击建筑打开建造菜单”的普通游玩状态。 */
    private boolean isNormalState(){
        if(state.isMenu() || locked() || state.isEditor()) return false;
        if(player == null || player.dead() || !player.isBuilder()) return false;
        if(Core.scene.hasDialog() || Core.scene.hasKeyboard()) return false;
        if(commandMode || schematicMode || rebuildMode || lineMode || selecting) return false;
        return mode == PlaceMode.none && block == null;
    }

    /**
     * 常态长按判定（空白开火 / 长按传送带升级）：只排除原版长按会排除的菜单、死亡、锁定、
     * 未选方块等状态，不检查 HUD 键盘/对话框焦点，避免移动端控件焦点导致长按升级失效。
     */
    private boolean isFreeLongPressState(){
        if(state.isMenu() || locked() || state.isEditor()) return false;
        if(player == null || player.dead()) return false;
        if(commandMode || schematicMode || rebuildMode || lineMode || selecting) return false;
        return mode == PlaceMode.none && block == null;
    }

    /**
     * 复刻 InputHandler.tileAt(float, float) 的屏幕坐标 -> 格子换算。
     * 原方法为包级可见（mindustry.input 包），无法直接调用。
     */
    private Tile cursorTile(float x, float y){
        Vec2 pos = Core.input.mouseWorld(x, y);
        if(selectedBlock()){
            pos.sub(block.offset, block.offset);
        }
        return world.tileWorld(pos.x, pos.y);
    }

    // ---------------- 功能 1：单击建筑打开建造分类菜单 ----------------

    /**
     * 尝试打开 cursor 上建筑对应的建造分类菜单并返回 true。
     * 只切换分类，不修改 control.input.block、lastConfig，也不调用 onPicked。
     */
    private boolean tryOpenBuildingMenu(Tile cursor){
        Building build = cursor.build;
        if(build == null || build.inFogTo(player.team())) return false;

        Block target = build instanceof ConstructBuild c ? c.current : build.block;
        // 核心不进入“单击建筑打开建造分类菜单”逻辑，交给原版点击以显示核心库存/配置
        if(target == null || target == Blocks.air || target instanceof CoreBlock || !target.isVisible() || !canPick(target)) return false;

        lastOpenMillis = Time.millis();
        openBuildMenu(target);
        return true;
    }

    /** 与 PlacementFragment 中 unlocked() 等价的解锁/可放置判定。 */
    private boolean canPick(Block block){
        return block.unlockedNowHost() && block.placeablePlayer
                && block.environmentBuildable() && block.supportsEnv(state.rules.env);
    }

    /** 确保 HUD 可见，并把建造面板切换到目标方块所在的分类；同时记录切换前的状态。 */
    private void openBuildMenu(Block target){
        PlacementFragment frag = ui.hudfrag.blockfrag;
        previousCategory = frag.currentCategory;
        previousShown = ui.hudfrag.shown;
        previousLogicHideHud = control.input.logicHideHud;
        previousCategoryChanged = false;

        ui.hudfrag.shown = true;
        control.input.logicHideHud = false;

        if(frag.currentCategory != target.category){
            frag.currentCategory = target.category;
            previousCategoryChanged = true;
            Core.app.post(frag::rebuild);
        }
    }

    /** 双击时撤销单击阶段对 HUD/分类做的临时改动。 */
    private void restoreMenuState(){
        ui.hudfrag.shown = previousShown;
        control.input.logicHideHud = previousLogicHideHud;

        if(previousCategoryChanged){
            PlacementFragment frag = ui.hudfrag.blockfrag;
            if(frag.currentCategory != previousCategory){
                frag.currentCategory = previousCategory;
                Core.app.post(frag::rebuild);
            }
        }
        previousCategoryChanged = false;
    }

    // ---------------- 功能 2：传送带长按拖拽折线 + 自动转向 ----------------

    /** 是否为空白地面（没有建筑，也没有墙体/岩石等方块）。 */
    private boolean isBlankGround(Tile tile){
        return tile != null && tile.build == null && tile.block() == Blocks.air;
    }

    /**
     * 常态下长按己方已建成的建筑，尝试生成其快速升级蓝图：
     * - 传送带类：自动升级整条连续传送带链；
     * - 墙体：升级与按住墙体相连的同类墙体群；
     * - 钻头：升级为同尺寸的下一档钻头。
     */
    private boolean startBuildingUpgrade(Tile cursor){
        Building build = cursor.build;
        if(build == null || build.team != player.team() || build.inFogTo(player.team())) return false;

        Block existing = build.block;
        if(isConveyorLike(existing)){
            return startConveyorUpgrade(cursor);
        }

        if(existing instanceof Wall){
            Block upgrade = findWallUpgrade(existing);
            if(upgrade == null) return false;
            Seq<Building> walls = collectConnectedWalls(build, existing, upgrade);
            return beginReplacementPlans(upgrade, walls, build);
        }

        if(existing instanceof Drill){
            Block upgrade = findDrillUpgrade(existing);
            if(upgrade == null) return false;
            return beginReplacementPlans(upgrade, Seq.with(build), build);
        }

        return false;
    }

    /** 直接把一组同尺寸建筑的替换计划加入待确认列表，并进入升级方块的放置模式。 */
    private boolean beginReplacementPlans(Block upgrade, Seq<Building> targets, Building anchor){
        selectPlans.clear();
        for(Building part : targets){
            if(part == null || part.team != player.team() || !upgrade.canReplace(part.block)) continue;
            BuildPlan plan = new BuildPlan(part.tileX(), part.tileY(), part.rotation, upgrade, part.config());
            plan.rotation = part.rotation;
            plan.animScale = 1f;
            selectPlans.add(plan);
        }
        if(selectPlans.isEmpty()) return false;

        block = upgrade;
        lastBlock = upgrade;
        mode = PlaceMode.placing;
        rotation = anchor.rotation;
        lastPlaced = null;

        if(!state.isPaused()){
            Fx.tapBlock.at(anchor.x, anchor.y, upgrade.size);
        }
        return true;
    }

    /** 查找墙体的下一档升级方块：优先使用原版线性升级链，模组墙体按防御属性取下一档。 */
    private Block findWallUpgrade(Block existing){
        Block next = nextVanillaWall(existing);
        if(next != null && canUseUpgrade(existing, next)) return next;

        Wall wall = (Wall)existing;
        Block best = null;
        for(Block candidate : content.blocks()){
            if(candidate == existing || !(candidate instanceof Wall) || candidate.size != existing.size) continue;
            if(!canUseUpgrade(existing, candidate)) continue;
            Wall cw = (Wall)candidate;
            // compare < 0 表示 a 档位低于 b，因此只有候选严格高于现有墙体才是升级
            if(wallCompare(wall, cw) >= 0) continue;
            if(best == null || wallCompare((Wall)best, cw) > 0){
                best = candidate;
            }
        }
        return best;
    }

    private Block nextVanillaWall(Block existing){
        if(existing == Blocks.copperWall) return Blocks.titaniumWall;
        if(existing == Blocks.titaniumWall) return Blocks.plastaniumWall;
        if(existing == Blocks.plastaniumWall) return Blocks.thoriumWall;
        if(existing == Blocks.thoriumWall) return Blocks.phaseWall;
        if(existing == Blocks.phaseWall) return Blocks.surgeWall;

        if(existing == Blocks.copperWallLarge) return Blocks.titaniumWallLarge;
        if(existing == Blocks.titaniumWallLarge) return Blocks.plastaniumWallLarge;
        if(existing == Blocks.plastaniumWallLarge) return Blocks.thoriumWallLarge;
        if(existing == Blocks.thoriumWallLarge) return Blocks.phaseWallLarge;
        if(existing == Blocks.phaseWallLarge) return Blocks.surgeWallLarge;

        if(existing == Blocks.berylliumWall) return Blocks.tungstenWall;
        if(existing == Blocks.tungstenWall) return Blocks.carbideWall;
        if(existing == Blocks.carbideWall) return Blocks.reinforcedSurgeWall;

        if(existing == Blocks.berylliumWallLarge) return Blocks.tungstenWallLarge;
        if(existing == Blocks.tungstenWallLarge) return Blocks.carbideWallLarge;
        if(existing == Blocks.carbideWallLarge) return Blocks.reinforcedSurgeWallLarge;
        return null;
    }

    private int wallCompare(Wall a, Wall b){
        int c = Float.compare(a.armor, b.armor);
        if(c != 0) return c;
        c = Float.compare(a.chanceDeflect, b.chanceDeflect);
        if(c != 0) return c;
        c = Integer.compare(a.health, b.health);
        if(c != 0) return c;
        return Boolean.compare(a.insulated, b.insulated);
    }

    /** 收集与起始墙体连通（含对角相邻）的同类己方墙体。 */
    private Seq<Building> collectConnectedWalls(Building start, Block wall, Block upgrade){
        final int maxWalls = 512;
        Seq<Building> found = new Seq<>();
        ObjectSet<Building> visited = new ObjectSet<>();
        Seq<Building> queue = new Seq<>();
        queue.add(start);
        visited.add(start);

        for(int qi = 0; qi < queue.size && found.size < maxWalls; qi++){
            Building cur = queue.get(qi);
            found.add(cur);
            int size = cur.block.size;
            int left = cur.tileX() - (size - 1) / 2;
            int bottom = cur.tileY() - (size - 1) / 2;
            int right = left + size - 1;
            int top = bottom + size - 1;

            for(int x = left - 1; x <= right + 1 && found.size + queue.size - qi - 1 < maxWalls; x++){
                for(int y = bottom - 1; y <= top + 1; y++){
                    Tile t = world.tile(x, y);
                    if(t == null || t.build == null) continue;
                    Building b = t.build;
                    if(b == cur || visited.contains(b)) continue;
                    if(b.team != player.team() || b.block != wall) continue;
                    if(!upgrade.canReplace(b.block)) continue;
                    visited.add(b);
                    queue.add(b);
                }
            }
        }
        return found;
    }

    /** 查找钻头的下一档升级方块。 */
    private Block findDrillUpgrade(Block existing){
        Block next = nextVanillaDrill(existing);
        if(next != null && canUseUpgrade(existing, next)) return next;

        Drill drill = (Drill)existing;
        Block best = null;
        for(Block candidate : content.blocks()){
            if(candidate == existing || !(candidate instanceof Drill) || candidate.size != existing.size) continue;
            if(!canUseUpgrade(existing, candidate)) continue;
            Drill cd = (Drill)candidate;
            // compare < 0 表示 a 档位低于 b，因此只有候选严格高于现有钻头才是升级
            if(drillCompare(drill, cd) >= 0) continue;
            if(best == null || drillCompare((Drill)best, cd) > 0){
                best = candidate;
            }
        }
        return best;
    }

    private Block nextVanillaDrill(Block existing){
        if(existing == Blocks.mechanicalDrill) return Blocks.pneumaticDrill;
        if(existing == Blocks.pneumaticDrill) return Blocks.laserDrill;
        if(existing == Blocks.laserDrill) return Blocks.blastDrill;
        return null;
    }

    private int drillCompare(Drill a, Drill b){
        int c = Integer.compare(a.tier, b.tier);
        if(c != 0) return c;
        c = Float.compare(b.drillTime, a.drillTime); // drillTime 越短档位越高
        if(c != 0) return c;
        return Integer.compare(a.health, b.health);
    }

    private boolean canUseUpgrade(Block existing, Block candidate){
        return candidate != null && candidate != existing
            && candidate.isVisible() && candidate.unlockedNowHost() && candidate.placeablePlayer
            && candidate.environmentBuildable() && candidate.supportsEnv(state.rules.env)
            && candidate.canReplace(existing);
    }

    /**
     * 常态下长按一座己方已建成的传送带类方块：自动挑选其可用的下一档升级方块，
     * 沿该传送带链向前后追踪到起点与终点，生成覆盖整条连续传送带的升级蓝图。
     */
    private boolean startConveyorUpgrade(Tile cursor){
        Building build = cursor.build;
        if(build == null || build.team != player.team() || build.inFogTo(player.team())) return false;

        Block existing = build.block;
        int family = conveyorFamily(existing);
        if(!isConveyorLike(existing) || family == -1) return false;

        Block upgrade = findAvailableConveyorUpgrade(existing);
        if(upgrade == null) return false;

        Seq<Building> chain = traceConveyorChain(build, upgrade, family);
        if(chain.isEmpty()) return false;

        block = upgrade;
        lastBlock = upgrade;
        mode = PlaceMode.placing;
        rotation = build.rotation;

        Building first = chain.first();
        lineStartX = first.tileX();
        lineStartY = first.tileY();
        lastLineX = cursor.x;
        lastLineY = cursor.y;
        lineMode = true;

        conveyorPath.clear();
        linePlans.clear();
        for(Building part : chain){
            conveyorPath.add(new Point2(part.tileX(), part.tileY()));
            BuildPlan plan = new BuildPlan(part.tileX(), part.tileY(), part.rotation, upgrade, upgrade.nextConfig());
            // 保留每格传送带原本的朝向，避免在终点或转弯处被路径方向改成错误朝向
            plan.rotation = part.rotation;
            plan.animScale = 1f;
            linePlans.add(plan);
        }

        conveyorAxis = -1;
        conveyorAnchorX = lineStartX;
        conveyorAnchorY = lineStartY;
        conveyorPathActive = true;
        conveyorChainLocked = true;

        if(!state.isPaused()){
            Fx.tapBlock.at(cursor.worldx() + upgrade.offset, cursor.worldy() + upgrade.offset, upgrade.size);
        }
        return true;
    }

    /** 从长按的传送带向两端追踪整条连续的同类传送带链，返回顺序为起点 -> 终点。 */
    private Seq<Building> traceConveyorChain(Building pressed, Block upgrade, int family){
        ObjectSet<Building> visited = new ObjectSet<>();
        Seq<Building> before = new Seq<>();
        visited.add(pressed);

        Building current = pressed;
        while(true){
            Building prev = findConveyorPredecessor(current, upgrade, family, visited);
            if(prev == null) break;
            before.add(prev);
            visited.add(prev);
            current = prev;
        }

        Seq<Building> chain = new Seq<>();
        for(int i = before.size - 1; i >= 0; i--){
            chain.add(before.get(i));
        }
        chain.add(pressed);

        current = pressed;
        while(true){
            Building next = findConveyorSuccessor(current, upgrade, family, visited);
            if(next == null) break;
            visited.add(next);
            chain.add(next);
            current = next;
        }
        return chain;
    }

    /** 查找输出方向指向 current 的上一格同类传送带（即向起点方向追踪）。 */
    private Building findConveyorPredecessor(Building current, Block upgrade, int family, ObjectSet<Building> visited){
        Tile tile = current.tile;
        if(tile == null || tile.build != current) return null;

        for(int dir = 0; dir < 4; dir++){
            Tile near = tile.nearby(dir);
            if(near == null || near.build == null) continue;
            Building b = near.build;
            if(b == current || visited.contains(b) || b.team != current.team) continue;
            if(!isConveyorLike(b.block) || conveyorFamily(b.block) != family || !upgrade.canReplace(b.block)) continue;
            if(b.front() == current) return b;
        }
        return null;
    }

    /** 沿当前传送带的输出方向查找下一格同类传送带（即向终点方向追踪）。 */
    private Building findConveyorSuccessor(Building current, Block upgrade, int family, ObjectSet<Building> visited){
        Tile tile = current.tile;
        if(tile == null || tile.build != current) return null;

        Tile nextTile = tile.nearby(current.rotation);
        if(nextTile == null || nextTile.build == null) return null;
        Building b = nextTile.build;
        if(b == current || visited.contains(b) || b.team != current.team) return null;
        if(!isConveyorLike(b.block) || conveyorFamily(b.block) != family || !upgrade.canReplace(b.block)) return null;
        return b;
    }

    /** 查找现有传送带类方块当前已解锁、可放置且可替换它的最低一档升级方块。 */
    private Block findAvailableConveyorUpgrade(Block existing){
        int family = conveyorFamily(existing);
        if(family == -1) return null;

        Block best = null;
        for(Block candidate : content.blocks()){
            if(candidate == existing || !isConveyorLike(candidate) || conveyorFamily(candidate) != family) continue;
            if(!candidate.isVisible() || !candidate.unlockedNowHost() || !candidate.placeablePlayer
                || !candidate.environmentBuildable() || !candidate.supportsEnv(state.rules.env)) continue;
            if(!candidate.canReplace(existing)) continue;
            // compare < 0 表示 existing 档位低于 candidate，因此只有候选严格高于现有方块才是升级
            if(compareConveyorTier(existing, candidate, family) >= 0) continue;

            if(best == null || compareConveyorTier(candidate, best, family) < 0){
                best = candidate;
            }
        }
        return best;
    }

    /** 传送带类方块所属的可升级家族：普通传送带 / 堆叠传送带 / 导管（物品管道）/ 液体管道。 */
    private int conveyorFamily(Block block){
        if(block instanceof Conveyor) return 0;
        if(block instanceof StackConveyor) return 1;
        if(block instanceof Duct) return 2;
        if(block instanceof Conduit) return 3;
        return -1;
    }

    /** 同家族内比较方块档位，返回值 < 0 表示 a 档位低于 b。 */
    private int compareConveyorTier(Block a, Block b, int family){
        int c;
        switch(family){
            case 0 -> {
                c = Float.compare(((Conveyor)a).displayedSpeed, ((Conveyor)b).displayedSpeed);
                if(c != 0) return c;
                return Integer.compare(a.health, b.health);
            }
            case 1 -> {
                c = Float.compare(((StackConveyor)a).speed, ((StackConveyor)b).speed);
                if(c != 0) return c;
                c = Integer.compare(a.itemCapacity, b.itemCapacity);
                if(c != 0) return c;
                return Integer.compare(a.health, b.health);
            }
            case 2 -> {
                Duct da = (Duct)a, db = (Duct)b;
                c = Boolean.compare(da.armored, db.armored);
                if(c != 0) return c;
                c = Float.compare(da.speed, db.speed);
                if(c != 0) return c;
                return Integer.compare(a.health, b.health);
            }
            case 3 -> {
                c = Float.compare(a.liquidCapacity, b.liquidCapacity);
                if(c != 0) return c;
                c = Float.compare(a.liquidPressure, b.liquidPressure);
                if(c != 0) return c;
                c = Boolean.compare(((Conduit)a).leaks, ((Conduit)b).leaks);
                if(c != 0) return c;
                return Integer.compare(a.health, b.health);
            }
        }
        return 0;
    }

    /** 传送带、导管、管道、堆叠传送带等共用 conveyorPlacement 的方块。 */
    private boolean isConveyorLike(Block b){
        return b != null && b.conveyorPlacement;
    }

    /**
     * 将拖拽终点扩展到 (tx, ty)，形成正交折线路径。
     * 主轴方向保持直线；当手指在垂直方向明显偏离（>=2 格）或已停止沿主轴移动时切换主轴，形成转角。
     */
    private void extendConveyorPath(int tx, int ty){
        if(conveyorPath.isEmpty()){
            conveyorPath.add(new Point2(tx, ty));
            conveyorAxis = -1;
            conveyorAnchorX = tx;
            conveyorAnchorY = ty;
            return;
        }

        Point2 end = conveyorPath.peek();
        int dx = tx - end.x, dy = ty - end.y;
        if(dx == 0 && dy == 0) return;

        if(conveyorAxis == -1){
            if(dx != 0 && Math.abs(dx) >= Math.abs(dy)){
                conveyorAxis = 0;
                conveyorAnchorY = end.y;
            }else{
                conveyorAxis = 1;
                conveyorAnchorX = end.x;
            }
        }

        if(conveyorAxis == 0){
            if(Math.abs(ty - conveyorAnchorY) >= 2 || (dx == 0 && ty != conveyorAnchorY)){
                conveyorAxis = 1;
                conveyorAnchorX = end.x;
                stepY(ty);
            }else{
                stepX(tx);
            }
        }else{
            if(Math.abs(tx - conveyorAnchorX) >= 2 || (dy == 0 && tx != conveyorAnchorX)){
                conveyorAxis = 0;
                conveyorAnchorY = end.y;
                stepX(tx);
            }else{
                stepY(ty);
            }
        }
    }

    private void stepX(int tx){
        while(!conveyorPath.isEmpty()){
            Point2 p = conveyorPath.peek();
            if(p.x == tx) break;
            int nx = p.x + Mathf.sign(tx - p.x);
            addTrailTile(nx, p.y);
        }
    }

    private void stepY(int ty){
        while(!conveyorPath.isEmpty()){
            Point2 p = conveyorPath.peek();
            if(p.y == ty) break;
            int ny = p.y + Mathf.sign(ty - p.y);
            addTrailTile(p.x, ny);
        }
    }

    /** 添加路径格；若手指回退到已走过的格子，则截断路径到该格。 */
    private void addTrailTile(int x, int y){
        if(!conveyorPath.isEmpty()){
            Point2 last = conveyorPath.peek();
            if(last.x == x && last.y == y) return;
        }

        for(int i = 0; i < conveyorPath.size; i++){
            Point2 p = conveyorPath.get(i);
            if(p.x == x && p.y == y){
                while(conveyorPath.size > i + 1){
                    conveyorPath.remove(conveyorPath.size - 1);
                }
                return;
            }
        }

        conveyorPath.add(new Point2(x, y));
    }

    /** 根据当前折线路径重建 linePlans，每格朝向下一个格子（终点沿用前一段方向）。 */
    private void rebuildConveyorLine(){
        linePlans.clear();
        if(block == null || conveyorPath.isEmpty()) return;

        int count = conveyorPath.size;
        for(int i = 0; i < count; i++){
            Point2 p = conveyorPath.get(i);
            int rot = rotation;
            if(i < count - 1){
                Point2 next = conveyorPath.get(i + 1);
                int r = Tile.relativeTo(p.x, p.y, next.x, next.y);
                if(r != -1) rot = r;
            }else if(i > 0){
                Point2 prev = conveyorPath.get(i - 1);
                int r = Tile.relativeTo(prev.x, prev.y, p.x, p.y);
                if(r != -1) rot = r;
            }

            rotation = rot;
            BuildPlan plan = new BuildPlan(p.x, p.y, rot, block, block.nextConfig());
            plan.animScale = 1f;
            linePlans.add(plan);
        }

        if(Core.settings.getBool("blockreplace")){
            linePlans.each(plan -> {
                Block replace = plan.block.getReplacement(plan, linePlans);
                if(replace.unlockedNow()){
                    plan.block = replace;
                }
            });
        }

        applyBridgeReplacement();
    }

    /**
     * 原版 {@code Placement.calculateBridges} 只对首尾共线的整条直线生效，
     * 因此折线路径需要按直线段拆分后分别调用原版 {@code block.handlePlacementLine(seg)}：
     * 传送带/导管/管道等各自的重建与桥替换逻辑都会在每一段独立触发。
     * 相邻两段共享转角格：若前一段已把转角格替换成桥端点则保留前一段结果，
     * 否则采用后一段的结果（例如后一段从转角格起桥）。
     */
    private void applyBridgeReplacement(){
        int count = linePlans.size;
        if(count <= 1) return;
        if(block == null || !isConveyorLike(block)) return;

        Seq<BuildPlan> merged = new Seq<>();
        int start = 0;

        while(start < count - 1){
            int end = start + 1;
            Point2 startPoint = conveyorPath.get(start);
            Point2 nextPoint = conveyorPath.get(start + 1);
            int dir = Tile.relativeTo(startPoint.x, startPoint.y, nextPoint.x, nextPoint.y);

            // 找到从 start 开始同一方向上的最长直线段 [start, end]
            while(end + 1 < count){
                Point2 a = conveyorPath.get(end);
                Point2 b = conveyorPath.get(end + 1);
                int nextDir = Tile.relativeTo(a.x, a.y, b.x, b.y);
                if(nextDir != dir) break;
                end++;
            }

            // 复制一份该直线段的计划，交给原版 handlePlacementLine 自动用桥替换障碍格
            Seq<BuildPlan> segment = new Seq<>();
            for(int i = start; i <= end; i++){
                segment.add(copyPlan(linePlans.get(i)));
            }
            block.handlePlacementLine(segment);

            if(merged.isEmpty()){
                merged.addAll(segment);
            }else{
                // 上一段的结果末尾与当前段开头都是同一个转角格
                BuildPlan previousCorner = merged.peek();
                BuildPlan currentCorner = segment.first();
                Block originalBlock = linePlans.get(start).block;
                boolean previousReplaced = previousCorner.block != originalBlock;
                boolean currentReplaced = currentCorner.block != originalBlock;

                if(currentReplaced && !previousReplaced){
                    merged.pop();
                    merged.addAll(segment);
                }else{
                    // 保留上一段的转角格（含其可能设置的桥配置），追加当前段其余计划
                    for(int i = 1; i < segment.size; i++){
                        merged.add(segment.get(i));
                    }
                }
            }

            start = end;
        }

        // 仅剩单格时直接把原计划保留下来
        if(merged.isEmpty()){
            merged.addAll(linePlans);
        }
        linePlans.set(merged);
    }

    private BuildPlan copyPlan(BuildPlan plan){
        BuildPlan copy = new BuildPlan(plan.x, plan.y, plan.rotation, plan.block, plan.config);
        // BuildPlan 构造器对部分方块会调整 rotation，这里保持原规划方向不变
        copy.rotation = plan.rotation;
        copy.animScale = plan.animScale;
        return copy;
    }
}