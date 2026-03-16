package cn.sleepybear;

/**
 * Backward-compatible entrypoint.
 * <p>
 * This project was initially generated from Maven archetype and used {@code cn.sleepybear.App}.
 * The real entrypoint is now {@code cn.sleepybear.Main}. Keeping this class avoids breaking
 * existing scripts/IDEs that still reference {@code App}.
 */
public class App {
    public static void main(String[] args) {
        Main.main(args);
    }
}
