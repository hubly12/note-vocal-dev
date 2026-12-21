package kr.noteblock.notevocal.client;

import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Base of the NoteVocal screens. Only widgets and methods that are the same in Minecraft 26.3 and 26.4 are used (the base
 * screen draws the widgets), because one jar runs on both.
 */
abstract class VScreen extends Screen {
    protected final Screen parent;

    VScreen(String title, Screen parent) {
        super(Component.literal(title));
        this.parent = parent;
    }

    protected Button button(int x, int y, int w, String label, Runnable action) {
        Button b = Button.builder(Component.literal(label), btn -> action.run()).bounds(x, y, w, 20).build();
        this.addRenderableWidget(b);
        return b;
    }

    protected Button button(int x, int y, int w, String label, String tip, Runnable action) {
        Button b = button(x, y, w, label, action);
        b.setTooltip(Tooltip.create(Component.literal(tip)));
        return b;
    }

    protected StringWidget text(int x, int y, int w, String text) {
        StringWidget s = new StringWidget(x, y, w, 10, Component.literal(text), Minecraft.getInstance().font);
        this.addRenderableWidget(s);
        return s;
    }

    /** A line of text centred on the screen. */
    protected StringWidget centered(int y, String text) {
        int w = Minecraft.getInstance().font.width(text);
        return text(this.width / 2 - w / 2, y, w, text);
    }

    protected EditBox editBox(int x, int y, int w, String value, int maxLength) {
        EditBox box = new EditBox(Minecraft.getInstance().font, x, y, w, 20, Component.literal(""));
        box.setMaxLength(maxLength);
        box.setValue(value);
        this.addRenderableWidget(box);
        return box;
    }

    protected VSlider slider(int x, int y, int w, String name, double min, double max, double step, double value,
                             DoubleFunction<String> format, DoubleConsumer onChange) {
        VSlider s = new VSlider(x, y, w, name, min, max, step, value, format, onChange);
        this.addRenderableWidget(s);
        return s;
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().gui.setScreen(this.parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** A slider over {@code min..max} snapped to {@code step}; its label is {@code name: format(value)}. */
    static final class VSlider extends AbstractSliderButton {
        private final String name;
        private final double min, max, step;
        private final DoubleFunction<String> format;
        private final DoubleConsumer onChange;
        private double actual;

        VSlider(int x, int y, int w, String name, double min, double max, double step, double value, DoubleFunction<String> format,
                DoubleConsumer onChange) {
            super(x, y, w, 20, Component.empty(), (clamp(value, min, max) - min) / (max - min));
            this.name = name;
            this.min = min;
            this.max = max;
            this.step = step;
            this.format = format;
            this.onChange = onChange;
            this.actual = snap(clamp(value, min, max));
            updateMessage();
        }

        private static double clamp(double v, double lo, double hi) {
            return Math.max(lo, Math.min(hi, v));
        }

        private double snap(double v) {
            return step <= 0 ? v : clamp(Math.round((v - min) / step) * step + min, min, max);
        }

        double actual() {
            return actual;
        }

        void set(double v) {
            actual = snap(clamp(v, min, max));
            this.value = (actual - min) / (max - min);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            if (name == null) return;
            setMessage(Component.literal(name + ": " + format.apply(actual)));
        }

        @Override
        protected void applyValue() {
            actual = snap(min + this.value * (max - min));
            updateMessage();
            onChange.accept(actual);
        }
    }
}
