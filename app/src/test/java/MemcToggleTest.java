import static org.junit.Assert.assertEquals;

import com.tcl.tv.pq.TvPqManager;
import java.util.Arrays;
import org.junit.Test;

/** No package, like tools/MemcToggle.java, which app_process runs on the TV. */
public class MemcToggleTest {
    private final TvPqManager tv = TvPqManager.getInstance();

    private void toggle() throws Exception { MemcToggle.main(new String[] {"toggle", "1"}); }

    @Test
    public void resetsMotionAndPutsItBack() throws Exception {
        for (boolean reportsSaved : new boolean[] {true, false}) {
            tv.reset(1, 1, reportsSaved);
            toggle();
            assertEquals(Arrays.asList(0, 1), tv.applied);
            assertEquals(1, (int) tv.saved.get("disc"));
        }
    }

    @Test
    public void leavingTheDiscHalfwayChangesNoSavedMotion() throws Exception {
        for (boolean reportsSaved : new boolean[] {true, false}) {
            for (int home : new int[] {0, 1, 3}) {
                tv.reset(2, home, reportsSaved);
                tv.onOff = () -> tv.open("home");
                toggle();
                String when = "home=" + home + " reportsSaved=" + reportsSaved;
                assertEquals(when, 2, (int) tv.saved.get("disc"));
                assertEquals(when, home, (int) tv.saved.get("home"));
                if (home != 0) assertEquals(when, home, tv.live());
            }
        }
    }

    @Test
    public void motionOffIsLeftAlone() throws Exception {
        tv.reset(0, 1, true);
        toggle();
        assertEquals(0, tv.applied.size());
    }

    @Test
    public void repairTurnsAStuckMainSwitchBackOnForThisInputOnly() throws Exception {
        tv.reset(0, 0, true);
        MemcToggle.main(new String[] {"repair"});
        assertEquals(1, (int) tv.saved.get("disc"));
        assertEquals(0, (int) tv.saved.get("home"));
        assertEquals(1, tv.live());
    }

    @Test
    public void repairLeavesAWorkingSwitchAlone() throws Exception {
        tv.reset(1, 1, true);
        MemcToggle.main(new String[] {"repair"});
        assertEquals(0, tv.applied.size());
    }
}
