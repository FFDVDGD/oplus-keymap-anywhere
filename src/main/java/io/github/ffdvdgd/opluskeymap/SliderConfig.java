package io.github.ffdvdgd.opluskeymap;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;

/** Editor coordinates are fractions of the same full-screen window used by native keys. */
final class SliderConfig {
    // Local binding IDs only: zero is unbound, positive values are Android key codes.
    static final int WHEEL_UP = -2, WHEEL_DOWN = -3;

    static final class End {
        float x, y;
        int code;
        String label = "";

        End(float x, float y) {
            this.x = x;
            this.y = y;
        }

        End(JSONObject data) throws JSONException {
            this((float) data.getDouble("x"), (float) data.getDouble("y"));
            if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1)) throw new JSONException("slider bounds");
            code = data.getInt("key");
            label = data.getString("label");
        }

        Point point(int width, int height) {
            return new Point(x * width, y * height);
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("x", x).put("y", y).put("key", code).put("label", label);
        }
    }

    final End minus, plus;
    int step = 2;
    int millis = 2000;

    SliderConfig(End minus, End plus) {
        this.minus = minus;
        this.plus = plus;
    }

    static List<SliderConfig> load(SharedPreferences prefs, String pkg) throws JSONException {
        JSONArray items = new JSONArray(prefs.getString(pkg, "[]"));
        List<SliderConfig> result = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject data = items.getJSONObject(i);
            SliderConfig item = new SliderConfig(new End(data.getJSONObject("minus")),
                    new End(data.getJSONObject("plus")));
            item.step = data.getInt("step");
            item.millis = data.getInt("millis");
            if (item.step < 1 || item.step > 10 || item.millis < 500 || item.millis > 5000) {
                throw new JSONException("slider speed");
            }
            result.add(item);
        }
        return result;
    }

    static void save(SharedPreferences prefs, String pkg, List<SliderConfig> sliders) throws JSONException {
        JSONArray items = new JSONArray();
        for (SliderConfig item : sliders) {
            if (item.minus.code == 0 && item.plus.code == 0) continue;
            items.put(new JSONObject().put("minus", item.minus.json()).put("plus", item.plus.json())
                    .put("step", item.step).put("millis", item.millis));
        }
        if (items.length() == 0) prefs.edit().remove(pkg).apply();
        else prefs.edit().putString(pkg, items.toString()).apply();
    }
}
