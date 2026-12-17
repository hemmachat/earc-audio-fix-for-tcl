import java.lang.reflect.Method;

/**
 * Toggles the TCL TV's Motion Clarity setting OFF and back to fix audio/video sync drift.
 * Uses setMotionClarity (not setMemcConfig) because it triggers the full pipeline reset
 * including DDM, which is what the TV's own menu does.
 * Never saves: the TV keeps Motion per input, so leaving halfway must not leave a saved "off" behind.
 * "repair" turns the main Motion switch back on, and saves it. The TV's menu only sets the level, so it can't undo a saved "off".
 * Runs via: CLASSPATH=/data/local/tmp/memc3.dex:/system_ext/framework/com.tcl.tv.display.jar app_process / MemcToggle toggle [delayMs] | repair
 */
public class MemcToggle {
    public static void main(String[] args) throws Exception {
        Class<?> pqClass = Class.forName("com.tcl.tv.pq.TvPqManager");
        Object pq = pqClass.getMethod("getInstance").invoke(null);
        Class<?> applyType = Class.forName("com.tcl.tv.pq.EnApplyType");
        Class<?> actType = Class.forName("com.tcl.tv.pq.EnTclActType");

        int mc = (int) pqClass.getMethod("getMotionClarity", int.class).invoke(pq, 0);
        int config = (int) pqClass.getMethod("getMemcConfig", int.class).invoke(pq, 0);
        System.out.println("motionClarity=" + mc + " memcConfig=" + config);

        if (args.length > 0 && args[0].equals("repair")) {
            if (mc != 0) {
                System.out.println("main switch is on, nothing to repair");
                return;
            }
            Object apply = ((Object[]) applyType.getMethod("values").invoke(null))[0]; // EN_APPLY_CURRENT
            Object act = ((Object[]) actType.getMethod("values").invoke(null))[2]; // EN_TCL_ACT_EXEC_SAVE
            Method setMC = pqClass.getMethod("setMotionClarity", int.class, applyType, int.class, actType);
            System.out.println("main switch was off, turned on: " + setMC.invoke(pq, 0, apply, 1, act));
            return;
        }

        if (args.length > 0 && args[0].equals("toggle")) {
            if (mc == 0) {
                System.out.println("Motion Clarity is already OFF, nothing to toggle");
                return;
            }
            long delay = args.length > 1 ? Long.parseLong(args[1]) : 3000;

            Object apply = ((Object[]) applyType.getMethod("values").invoke(null))[0]; // EN_APPLY_CURRENT
            Object act = ((Object[]) actType.getMethod("values").invoke(null))[0]; // EN_TCL_ACT_EXEC
            Method setMC = pqClass.getMethod("setMotionClarity", int.class, applyType, int.class, actType);

            System.out.println("Setting Motion Clarity to OFF...");
            boolean r1 = (boolean) setMC.invoke(pq, 0, apply, 0, act);
            System.out.println("  result: " + r1);

            Thread.sleep(delay);

            // another input may be open by now, with its own value (if that is off, it gets this one until it is next opened)
            int now = (int) pqClass.getMethod("getMotionClarity", int.class).invoke(pq, 0);
            int back = now != 0 ? now : mc;
            System.out.println("Restoring Motion Clarity to " + back + "...");
            boolean r2 = (boolean) setMC.invoke(pq, 0, apply, back, act);
            System.out.println("  result: " + r2);

            int afterMc = (int) pqClass.getMethod("getMotionClarity", int.class).invoke(pq, 0);
            int afterConfig = (int) pqClass.getMethod("getMemcConfig", int.class).invoke(pq, 0);
            System.out.println("After: motionClarity=" + afterMc + " memcConfig=" + afterConfig);
        }
    }
}
