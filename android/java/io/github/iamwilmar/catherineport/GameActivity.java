package io.github.iamwilmar.catherineport;

import android.app.NativeActivity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;

// La NativeActivity del juego con un mando en pantalla, como en un emulador:
//   - stick izquierdo abajo a la izquierda (analógico, con zona muerta);
//   - cruceta en el centro-izquierda;
//   - A/B/X/Y a la derecha, en las posiciones del mando de la consola (B abajo, A a la derecha, X arriba, Y a la izquierda);
//   - L y R arriba a los lados, y + / - arriba en el centro.
// Cada dedo cuenta por separado: se puede mover con el stick y pulsar A a la vez.
// Los botones y el stick llegan al loader (android_main.cpp: setOverlayButtons / setOverlayStick) y se suman a los del
// mando físico. Para ocultarlo: un fichero "sin_controles" en la carpeta del juego (la de files/carpeta.txt).
public final class GameActivity extends NativeActivity {
    // Mismos bits que nn::hid::NpadButton en android_main.cpp (kA, kB, …).
    private static final long BTN_A = 1L << 0, BTN_B = 1L << 1, BTN_X = 1L << 2, BTN_Y = 1L << 3;
    private static final long L = 1L << 6, R = 1L << 7;
    private static final long PLUS = 1L << 10, MINUS = 1L << 11;
    private static final long LEFT = 1L << 12, UP = 1L << 13, RIGHT = 1L << 14, DOWN = 1L << 15;

    // Definidos en android_main.cpp; solo se llaman con la NativeActivity ya cargada (desde onCreate en adelante).
    private static native void setOverlayButtons(long mask);
    private static native void setOverlayStick(int x, int y);

    private PadView pad;

    // DIAGNÓSTICO (versión de prueba): con DIAG = true se escribe overlay_log.txt en la carpeta del juego y el borde del
    // mando se dibuja en rojo. Para la versión final, poner DIAG = false.
    static final boolean DIAG = true;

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

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        File log = new File(gameFolder(), "overlay_log.txt");
        boolean hidden = hiddenByUser();
        diag(log, "inicio: android " + Build.VERSION.SDK_INT + ", modelo " + Build.MODEL + ", sin_controles=" + hidden);
        if (!hidden) {
            try {
                pad = new PadView(this, log);
                addContentView(pad, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                diag(log, "overlay añadido");
            } catch (Throwable t) {
                diag(log, "error al añadir el overlay: " + t);
            }
        }
    }

    @Override
    protected void onPause() {
        // Si la app pierde el foco con un dedo encima, que no se quede nada pulsado.
        if (pad != null) pad.releaseAll();
        super.onPause();
    }

    private boolean hiddenByUser() {
        try {
            String path = new String(Files.readAllBytes(new File(getFilesDir(), "carpeta.txt").toPath())).trim();
            return !path.isEmpty() && new File(path, "sin_controles").exists();
        } catch (IOException e) {
            return false;
        }
    }

    // Dibuja el mando y convierte los toques en botones y en el stick. Ocupa toda la pantalla, pero solo reacciona a los
    // toques que caen en un control; el resto sigue llegando a la ventana del juego.
    private static final class PadView extends View {
        private static final class Button {
            final long bit;
            final float cx, cy, r;
            final int kind;   // 0 letra, 1 flecha arriba, 2 abajo, 3 izquierda, 4 derecha
            final String label;

            Button(long bit, float cx, float cy, float r, int kind, String label) {
                this.bit = bit;
                this.cx = cx;
                this.cy = cy;
                this.r = r;
                this.kind = kind;
                this.label = label;
            }

            boolean contains(float x, float y) {
                float dx = x - cx, dy = y - cy;
                return dx * dx + dy * dy <= r * r;
            }
        }

        private static final float STICK_DEAD = 0.12f;  // zona muerta, en fracción del radio

        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private final Paint debug = new Paint();
        private final File log;
        private boolean loggedDraw = false;
        private int touches = 0;
        private Button[] buttons = new Button[0];

        // Stick izquierdo: centro, radio de la base y dónde está el dedo que lo mueve (-1: ninguno).
        private float stickX, stickY, stickR;
        private int stickId = -1;
        private float knobX, knobY;

        private long pressed = 0;
        private int sentX = 0, sentY = 0;
        private long sentButtons = 0;

        PadView(Context context, File log) {
            super(context);
            this.log = log;
            debug.setStyle(Paint.Style.STROKE);
            debug.setStrokeWidth(6f);
            debug.setColor(Color.RED);
            setBackgroundColor(Color.TRANSPARENT);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(4f);
            stroke.setColor(Color.argb(170, 255, 255, 255));
            text.setColor(Color.argb(230, 255, 255, 255));
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            // Medidas relativas a la altura (la pantalla va en horizontal). El margen derecho deja libre el borde donde
            // empieza el gesto de "atrás" del sistema, que abre el panel de ajustes (android_main.cpp: kEdgePixels).
            float s = Math.min(w, h);
            float b = s * 0.13f;    // distancia del centro de la cruceta / de los botones
            float r = b * 0.45f;    // radio de cada botón
            float mr = s * 0.06f;   // + y -
            float shR = s * 0.075f; // L y R

            // Stick izquierdo, abajo a la izquierda.
            stickX = w * 0.10f;
            stickY = h * 0.66f;
            stickR = s * 0.16f;
            knobX = stickX;
            knobY = stickY;

            float dx = w * 0.33f, dy = h * 0.60f;   // cruceta (lejos del stick)
            float fx = w * 0.78f, fy = h * 0.60f;   // A B X Y
            buttons = new Button[] {
                    new Button(UP, dx, dy - b, r, 1, null),
                    new Button(DOWN, dx, dy + b, r, 2, null),
                    new Button(LEFT, dx - b, dy, r, 3, null),
                    new Button(RIGHT, dx + b, dy, r, 4, null),
                    new Button(BTN_A, fx + b, fy, r, 0, "A"),
                    new Button(BTN_B, fx, fy + b, r, 0, "B"),
                    new Button(BTN_X, fx, fy - b, r, 0, "X"),
                    new Button(BTN_Y, fx - b, fy, r, 0, "Y"),
                    new Button(L, w * 0.14f, h * 0.14f, shR, 0, "L"),
                    new Button(R, w * 0.86f, h * 0.14f, shR, 0, "R"),
                    new Button(MINUS, w * 0.44f, h * 0.14f, mr, 0, "-"),
                    new Button(PLUS, w * 0.56f, h * 0.14f, mr, 0, "+"),
            };
            text.setTextSize(r * 0.8f);
            diag(log, "tamaño de la vista " + w + "x" + h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (DIAG) {
                if (!loggedDraw) {
                    loggedDraw = true;
                    diag(log, "primer dibujo del overlay");
                }
                canvas.drawRect(3, 3, getWidth() - 3, getHeight() - 3, debug);
            }
            // Stick: base y mando dentro de la base.
            fill.setColor(Color.argb(45, 255, 255, 255));
            canvas.drawCircle(stickX, stickY, stickR, fill);
            canvas.drawCircle(stickX, stickY, stickR, stroke);
            fill.setColor(Color.argb(stickId != -1 ? 150 : 90, 255, 255, 255));
            canvas.drawCircle(knobX, knobY, stickR * 0.45f, fill);

            for (Button b : buttons) {
                boolean down = (pressed & b.bit) != 0;
                fill.setColor(Color.argb(down ? 150 : 60, 255, 255, 255));
                canvas.drawCircle(b.cx, b.cy, b.r, fill);
                canvas.drawCircle(b.cx, b.cy, b.r, stroke);
                if (b.kind == 0) {
                    float baseline = b.cy - (text.descent() + text.ascent()) / 2f;
                    canvas.drawText(b.label, b.cx, baseline, text);
                } else {
                    drawArrow(canvas, b);
                }
            }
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

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            int idx = e.getActionIndex();
            boolean lifting = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP;
            boolean cancel = action == MotionEvent.ACTION_CANCEL;
            int liftingId = lifting ? e.getPointerId(idx) : -1;

            if (cancel) {
                stickId = -1;
            } else {
                // Un dedo que cae sobre el stick (si no hay ya otro moviéndolo) pasa a ser el del stick.
                if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && stickId == -1
                        && inStick(e.getX(idx), e.getY(idx))) {
                    stickId = e.getPointerId(idx);
                }
                if (liftingId != -1 && liftingId == stickId) stickId = -1;
            }

            long mask = 0;
            float kx = 0, ky = 0;
            if (!cancel) {
                for (int i = 0; i < e.getPointerCount(); i++) {
                    if (i == idx && lifting) continue;  // el dedo que se levanta sigue en la lista
                    int id = e.getPointerId(i);
                    float x = e.getX(i), y = e.getY(i);
                    if (id == stickId) {
                        float dx = (x - stickX) / stickR, dy = (y - stickY) / stickR;
                        float len = (float) Math.sqrt(dx * dx + dy * dy);
                        if (len > 1f) { dx /= len; dy /= len; len = 1f; }
                        knobX = stickX + dx * stickR;
                        knobY = stickY + dy * stickR;
                        if (len > STICK_DEAD) {
                            // Hacia arriba es positivo, como en el stick del mando.
                            kx = dx * (len - STICK_DEAD) / (1f - STICK_DEAD);
                            ky = -dy * (len - STICK_DEAD) / (1f - STICK_DEAD);
                        }
                    } else {
                        mask |= buttonsAt(x, y);
                    }
                }
            }
            if (stickId == -1) { knobX = stickX; knobY = stickY; }

            int sx = Math.round(kx * 32767f), sy = Math.round(ky * 32767f);
            if (mask != sentButtons) { sentButtons = mask; setOverlayButtons(mask); }
            if (sx != sentX || sy != sentY) { sentX = sx; sentY = sy; setOverlayStick(sx, sy); }
            if (mask != pressed) pressed = mask;
            if (DIAG && touches++ < 40)
                diag(log, "toque acción " + action + " x=" + (int) e.getX(0) + " y=" + (int) e.getY(0) + " botones=" + mask);
            invalidate();
            return stickId != -1 || mask != 0 || inStick(e.getX(0), e.getY(0));
        }

        // Suelta todo: se llama al pausar la app.
        void releaseAll() {
            stickId = -1;
            knobX = stickX;
            knobY = stickY;
            pressed = 0;
            sentButtons = 0;
            sentX = 0;
            sentY = 0;
            setOverlayButtons(0);
            setOverlayStick(0, 0);
            invalidate();
        }

        private boolean inStick(float x, float y) {
            float dx = x - stickX, dy = y - stickY;
            return stickR > 0 && dx * dx + dy * dy <= stickR * stickR * 1.3f * 1.3f;
        }

        private long buttonsAt(float x, float y) {
            long m = 0;
            for (Button b : buttons) if (b.contains(x, y)) m |= b.bit;
            return m;
        }
    }
}
