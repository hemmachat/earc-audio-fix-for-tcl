/**
 * Gets or sets the TCL TV's extra eARC sound delay (ms) for the audio input in use; the TV stores it per input.
 * Runs via: CLASSPATH=/data/local/tmp/spdifdelay.dex:/apex/com.tcl.tcore/javalib/tcl-framework.jar app_process / SpdifDelay [-100..300]
 * Negative values shorten the time the TV holds sound back for the picture (the TV reports min=-100).
 */
public class SpdifDelay {
    public static void main(String[] args) throws Exception {
        Class<?> cls = Class.forName("tcl.media.TAudioManager");
        Object mgr = cls.getMethod("getInstance").invoke(null);
        System.out.println("delay=" + cls.getMethod("getSpdifDelay").invoke(mgr));
        if (args.length == 0) return;
        int ms = Integer.parseInt(args[0]);
        if (ms < -100 || ms > 300) throw new IllegalArgumentException("-100 to 300 ms");
        cls.getMethod("setSpdifDelay", int.class).invoke(mgr, ms);
        System.out.println("delay now=" + cls.getMethod("getSpdifDelay").invoke(mgr));
    }
}
