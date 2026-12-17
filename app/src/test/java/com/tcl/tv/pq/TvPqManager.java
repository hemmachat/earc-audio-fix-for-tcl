package com.tcl.tv.pq;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Stand-in for the TV's picture service: Motion is saved per input, and opening an input applies its saved value. */
public class TvPqManager {
    private static final TvPqManager TV = new TvPqManager();
    public static TvPqManager getInstance() { return TV; }

    public final Map<String, Integer> saved = new HashMap<>();
    public final List<Integer> applied = new ArrayList<>();
    public boolean reportsSaved;
    public Runnable onOff;
    private String input;

    public void reset(int disc, int home, boolean reportsSaved) {
        saved.put("disc", disc);
        saved.put("home", home);
        this.reportsSaved = reportsSaved;
        onOff = null;
        open("disc");
        applied.clear();
    }

    public void open(String input) {
        this.input = input;
        applied.add(saved.get(input));
    }

    public int live() { return applied.get(applied.size() - 1); }

    public int getMotionClarity(int window) { return reportsSaved || applied.isEmpty() ? saved.get(input) : live(); }
    public int getMemcConfig(int window) { return getMotionClarity(window); }

    public boolean setMotionClarity(int window, EnApplyType apply, int value, EnTclActType act) {
        if (act != EnTclActType.EN_TCL_ACT_EXEC) saved.put(input, value);
        if (act != EnTclActType.EN_TCL_ACT_SAVE) applied.add(value);
        if (value == 0 && onOff != null) onOff.run();
        return true;
    }
}
