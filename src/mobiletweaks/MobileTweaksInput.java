package mobiletweaks;

import arc.Core;
import arc.input.KeyCode;
import arc.math.geom.Vec2;
import arc.util.Time;
import mindustry.content.Blocks;
import mindustry.gen.Building;
import mindustry.input.MobileInput;
import mindustry.input.PlaceMode;
import mindustry.type.Category;
import mindustry.ui.fragments.PlacementFragment;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock.ConstructBuild;

import static mindustry.Vars.*;

/**
 * 移动端输入扩展。
 *
 * 功能 1：在常态（未选方块、未处于放置/拆除/指挥等模式）下单击一座建筑，
 * 只打开该建筑对应的建造分类菜单，不自动选中方块；
 * 之后在建造菜单中点击对应方块图标即可选中并进入放置模式。
 *
 * 双击仍走原版逻辑（例如双击炮台进入控制）：第一次点击会记录双击候选并暂时切换菜单，
 * 若紧接着收到双击的第二击，则回滚菜单状态后交给 MobileInput.tap 处理。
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

    @Override
    public boolean tap(float x, float y, int count, KeyCode button){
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
    public void reset(){
        super.reset();
        lastOpenMillis = -1;
        previousCategoryChanged = false;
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
     * 复刻 InputHandler.tileAt(float, float) 的屏幕坐标 -> 格子换算。
     * 原方法为包级可见（mindustry.input 包），无法直接调用；此处调用时 block 恒为 null，
     * 因此不需要考虑方块 offset 修正。
     */
    private Tile cursorTile(float x, float y){
        Vec2 pos = Core.input.mouseWorld(x, y);
        return world.tileWorld(pos.x, pos.y);
    }

    /**
     * 尝试打开 cursor 上建筑对应的建造分类菜单并返回 true。
     * 只切换分类，不修改 control.input.block、lastConfig，也不调用 onPicked。
     */
    private boolean tryOpenBuildingMenu(Tile cursor){
        Building build = cursor.build;
        if(build == null || build.inFogTo(player.team())) return false;

        Block target = build instanceof ConstructBuild c ? c.current : build.block;
        if(target == null || target == Blocks.air || !target.isVisible() || !canPick(target)) return false;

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
}