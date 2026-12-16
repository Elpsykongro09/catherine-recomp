package io.github.iamwilmar.catherineport;

import android.app.NativeActivity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;

// La NativeActivity del juego con un mando en pantalla, como en un emulador.
//
// Los toques NO los lee Java: los lee el loader (android_main.cpp, update_overlay) con pad_layout.h, y se suman a los del
// mando físico. Este fichero solo DIBUJA el mando, en una ventana transparente que no recibe toques (FLAG_NOT_TOUCHABLE),
// así los toques siguen llegando al juego. Las medidas de abajo son las de pad_layout.h: si cambias una, cambia la otra.
//
// Para ocultarlo: un fichero "sin_controles" en la carpeta del juego (la de files/carpeta.txt).
public final class GameActivity extends NativeActivity {
    // Mismos bits que nn::hid::NpadButton (pad_layout.h).
    static final long BTN_A = 1L << 0, BTN_B = 1L << 1, BTN_X = 1L << 2, BTN_Y = 1L << 3;
    static final long BTN_L = 1L << 6, BTN_R = 1L << 7;
    static final long BTN_PLUS = 1L << 10, BTN_MINUS = 1L << 11;
    static final long BTN_LEFT = 1L << 12, BTN_UP = 1L << 13, BTN_RIGHT = 1L << 14, BTN_DOWN = 1L << 15;

    // Estado del mando, tal como lo calcula el loader. Solo se llaman con la NativeActivity ya cargada.
    static native long overlayButtons();
    static native int overlayStickX();
    static native int overlayStickY();
    static native void releaseOverlay();

    // DIAGNÓSTICO (versión de prueba): con DIAG = true se escribe overlay_log.txt en la carpeta del juego. Para la versión
    // final, poner DIAG = false.
    static final boolean DIAG = true;

    private PadView pad;
    private boolean hidden;
    private boolean added;
    private File logFile;

    static void diag(File log, String msg) {
        if (!DIAG || log == null) return;
        try (FileWriter w = new FileWriter(log, true)) {
            w.write(System.currentTimeMillis() + " " + msg + "\n");
        } catch (IOException e) {
            // sin registro: nada más que hacer
        }
    }

    private File gameFolder() {
        try {
            String path = new String(Files.readAllBytes(new File(getFilesDir(), "carpeta.txt").toPath())).trim();
            if (!path.isEmpty()) return new File(path);
        } catch (IOException e) {
            // sin carpeta guardada
        }
        return getFilesDir();
    }

    private boolean hiddenByUser() {
        return new File(gameFolder(), "sin_controles").exists();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        logFile = new File(gameFolder(), "overlay_log.txt");
        hidden = hiddenByUser();
        diag(logFile, "inicio: android " + Build.VERSION.SDK_INT + ", modelo " + Build.MODEL + ", sin_controles=" + hidden);
        pad = new PadView(this, logFile);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // El token de la ventana solo existe cuando la actividad ya está en pantalla.
        if (!hidden && !added) addOverlay();
    }

    @Override
    protected void onPause() {
        removeOverlay();
        releaseOverlay();  // que no se quede ningún botón pulsado al perder el foco
        super.onPause();
    }

    private void addOverlay() {
        try {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.token = getWindow().getDecorView().getWindowToken();
            if (lp.token == null) {
                diag(logFile, "sin token de ventana: no se añade el overlay");
                return;
            }
            lp.setTitle("mando de pantalla");
            getWindowManager().addView(pad, lp);
            added = true;
            diag(logFile, "ventana del overlay añadida");
        } catch (Throwable t) {
            diag(logFile, "error al añadir la ventana del overlay: " + t);
        }
    }

    private void removeOverlay() {
        if (!added) return;
        try {
            getWindowManager().removeView(pad);
        } catch (Throwable t) {
            diag(logFile, "error al quitar la ventana del overlay: " + t);
        }
        added = false;
    }

    // Dibuja el mando leyendo el estado del loader unas 30 veces por segundo. No recibe toques.
    private static final class PadView extends View {
        private static final float STICK_DEAD = 0.12f;

        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint debug = new Paint();
        private final Path arrow = new Path();
        private final File log;
        private boolean loggedDraw;

        // Medidas (ver pad_layout.h). Se calculan al conocer el tamaño de la pantalla.
        private float stickX, stickY, stickR;
        private Button[] buttons = new Button[0];

        PadView(Context context, File log) {
            super(context);
            this.log = log;
            setBackgroundColor(Color.TRANSPARENT);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(4f);
            ring.setColor(Color.argb(190, 255, 255, 255));
            text.setColor(Color.argb(235, 255, 255, 255));
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(Typeface.DEFAULT_BOLD);
            debug.setStyle(Paint.Style.STROKE);
            debug.setStrokeWidth(6f);
            debug.setColor(Color.RED);
        }

        private static final class Button {
            final long bit;
            final float cx, cy, r;
            final int kind;   // 0 letra, 1 arriba, 2 abajo, 3 izquierda, 4 derecha
            final String label;

            Button(long bit, float cx, float cy, float r, int kind, String label) {
                this.bit = bit;
                this.cx = cx;
                this.cy = cy;
                this.r = r;
                this.kind = kind;
                this.label = label;
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            float s = Math.min(w, h);
            float b = s * 0.13f, r = b * 0.45f, mr = s * 0.06f, shR = s * 0.075f;
            stickX = w * 0.10f;
            stickY = h * 0.66f;
            stickR = s * 0.16f;
            float dx = w * 0.33f, dy = h * 0.60f;
            float fx = w * 0.78f, fy = h * 0.60f;
            buttons = new Button[] {
                    new Button(BTN_UP, dx, dy - b, r, 1, null),
                    new Button(BTN_DOWN, dx, dy + b, r, 2, null),
                    new Button(BTN_LEFT, dx - b, dy, r, 3, null),
                    new Button(BTN_RIGHT, dx + b, dy, r, 4, null),
                    new Button(BTN_A, fx + b, fy, r, 0, "A"),
                    new Button(BTN_B, fx, fy + b, r, 0, "B"),
                    new Button(BTN_X, fx, fy - b, r, 0, "X"),
                    new Button(BTN_Y, fx - b, fy, r, 0, "Y"),
                    new Button(BTN_L, w * 0.14f, h * 0.14f, shR, 0, "L"),
                    new Button(BTN_R, w * 0.86f, h * 0.14f, shR, 0, "R"),
                    new Button(BTN_MINUS, w * 0.44f, h * 0.14f, mr, 0, "-"),
                    new Button(BTN_PLUS, w * 0.56f, h * 0.14f, mr, 0, "+"),
            };
            text.setTextSize(r * 0.8f);
            diag(log, "tamaño del overlay " + w + "x" + h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (DIAG) {
                if (!loggedDraw) {
                    loggedDraw = true;
                    diag(log, "primer dibujo del overlay");
                }
                canvas.drawRect(3, 3, getWidth() - 3, getHeight() - 3, debug);
            }

            long pressed = overlayButtons();
            int lx = overlayStickX(), ly = overlayStickY();

            // Stick: la base y el mando, que se mueve según el estado del loader (y positivo es arriba).
            fill.setColor(Color.argb(45, 255, 255, 255));
            canvas.drawCircle(stickX, stickY, stickR, fill);
            canvas.drawCircle(stickX, stickY, stickR, ring);
            float knobX = stickX + lx / 32767f * stickR;
            float knobY = stickY - ly / 32767f * stickR;
            fill.setColor(Color.argb(lx != 0 || ly != 0 ? 150 : 90, 255, 255, 255));
            canvas.drawCircle(knobX, knobY, stickR * 0.45f, fill);

            for (Button b : buttons) {
                boolean down = (pressed & b.bit) != 0;
                fill.setColor(Color.argb(down ? 150 : 60, 255, 255, 255));
                canvas.drawCircle(b.cx, b.cy, b.r, fill);
                canvas.drawCircle(b.cx, b.cy, b.r, ring);
                if (b.kind == 0) {
                    float baseline = b.cy - (text.descent() + text.ascent()) / 2f;
                    canvas.drawText(b.label, b.cx, baseline, text);
                } else {
                    drawArrow(canvas, b);
                }
            }
            postInvalidateDelayed(33);
        }

        // Triángulo apuntando en la dirección del botón de la cruceta.
        private void drawArrow(Canvas canvas, Button b) {
            float k = b.r * 0.45f;
            arrow.reset();
            switch (b.kind) {
                case 1: arrow.moveTo(b.cx, b.cy - k); arrow.lineTo(b.cx - k, b.cy + k * 0.6f); arrow.lineTo(b.cx + k, b.cy + k * 0.6f); break;
                case 2: arrow.moveTo(b.cx, b.cy + k); arrow.lineTo(b.cx - k, b.cy - k * 0.6f); arrow.lineTo(b.cx + k, b.cy - k * 0.6f); break;
                case 3: arrow.moveTo(b.cx - k, b.cy); arrow.lineTo(b.cx + k * 0.6f, b.cy - k); arrow.lineTo(b.cx + k * 0.6f, b.cy + k); break;
                default: arrow.moveTo(b.cx + k, b.cy); arrow.lineTo(b.cx - k * 0.6f, b.cy - k); arrow.lineTo(b.cx - k * 0.6f, b.cy + k); break;
            }
            arrow.close();
            canvas.drawPath(arrow, text);
        }
    }
}
