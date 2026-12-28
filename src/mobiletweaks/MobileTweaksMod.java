package mobiletweaks;

import mindustry.Vars;
import mindustry.mod.Mod;

/**
 * Mobile Tweaks：移动端操作优化 Mod（纯客户端，仅修改输入层）。
 *
 * - 功能 1（已实现）：常态单击建筑 -> 仅打开其所在建造分类菜单，不自动选中方块；
 *   之后在建造菜单中点击对应方块图标即可选中。
 * - 后续规划：双击建筑直接进入该建筑的放置模式；常态长按拖拽框选建筑后批量复制/拆除/修复。
 */
public class MobileTweaksMod extends Mod{
    @Override
    public void init(){
        if(Vars.mobile){
            // 替换 Control 当前的 InputHandler；之后的 ClientLoadEvent 会把新实例 add() 进输入处理器。
            Vars.control.setInput(new MobileTweaksInput());
        }
    }
}