package cn.sleepybear;

/**
 * 向后兼容的入口点。
 * <p>
 * 该项目最初由 Maven archetype 生成并使用 {@code cn.sleepybear.App}。
 * 现在的实际入口点是 {@code cn.sleepybear.Main}。保留此类是为了避免破坏
 * 仍在使用 {@code App} 的现有脚本或 IDE 配置。
 */
public class App {
    /**
     * 兼容旧启动类名称的委托入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        Main.main(args);
    }
}
