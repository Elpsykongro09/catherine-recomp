#pragma once
// Mando de pantalla: dónde está cada botón y el stick, y qué botones pulsa cada dedo. No depende de Android, así que se
// prueba en el PC. Las medidas son las mismas que dibuja GameActivity.java: si cambias una, cambia la otra.
// Los bits son los de nn::hid::NpadButton (kA = bit 0, kB = 1, …), los mismos que kA, kB… de android_main.cpp.

#include <cmath>
#include <cstdint>

namespace pad {

constexpr uint64_t kA = 1ull << 0, kB = 1ull << 1, kX = 1ull << 2, kY = 1ull << 3;
constexpr uint64_t kL = 1ull << 6, kR = 1ull << 7, kPlus = 1ull << 10, kMinus = 1ull << 11;
constexpr uint64_t kLeft = 1ull << 12, kUp = 1ull << 13, kRight = 1ull << 14, kDown = 1ull << 15;

struct Button {
    uint64_t bit;
    float cx, cy, r;
};

struct Layout {
    float stick_x, stick_y, stick_r;
    Button buttons[12];
    int count;
};

// Un dedo sobre la pantalla, en píxeles de la ventana.
struct Pointer {
    int32_t id;
    float x, y;
};

struct State {
    uint64_t buttons = 0;
    int32_t lx = 0, ly = 0;  // stick izquierdo: -32767..32767, y positivo arriba
};

// Medidas relativas a la pantalla en horizontal: s es la altura (o el ancho si fuera más corta).
inline Layout make_layout(int w, int h) {
    Layout L{};
    const float W = static_cast<float>(w), H = static_cast<float>(h);
    const float s = W < H ? W : H;
    const float b = s * 0.13f;     // distancia del centro de la cruceta / de los botones
    const float r = b * 0.45f;     // radio de cada botón de la cruceta y de los de cara
    const float mr = s * 0.06f;    // + y -
    const float shR = s * 0.075f;  // L y R
    L.stick_x = W * 0.10f;
    L.stick_y = H * 0.66f;
    L.stick_r = s * 0.16f;
    const float dx = W * 0.33f, dy = H * 0.60f;  // cruceta
    const float fx = W * 0.78f, fy = H * 0.60f;  // A B X Y
    const Button list[12] = {
            {kUp, dx, dy - b, r},          {kDown, dx, dy + b, r},        {kLeft, dx - b, dy, r},
            {kRight, dx + b, dy, r},       {kA, fx + b, fy, r},           {kB, fx, fy + b, r},
            {kX, fx, fy - b, r},           {kY, fx - b, fy, r},           {kL, W * 0.14f, H * 0.14f, shR},
            {kR, W * 0.86f, H * 0.14f, shR}, {kMinus, W * 0.44f, H * 0.14f, mr}, {kPlus, W * 0.56f, H * 0.14f, mr},
    };
    for (int i = 0; i < 12; i++) L.buttons[i] = list[i];
    L.count = 12;
    return L;
}

inline uint64_t button_at(const Layout& L, float x, float y) {
    uint64_t m = 0;
    for (int i = 0; i < L.count; i++) {
        const Button& b = L.buttons[i];
        const float dx = x - b.cx, dy = y - b.cy;
        if (dx * dx + dy * dy <= b.r * b.r) m |= b.bit;
    }
    return m;
}

// La zona del stick es un poco más grande que su base, para que sea fácil agarrarlo.
inline bool in_stick_zone(const Layout& L, float x, float y) {
    const float dx = x - L.stick_x, dy = y - L.stick_y;
    const float z = L.stick_r * 1.3f;
    return dx * dx + dy * dy <= z * z;
}

// Valor del stick para un dedo sobre él: dirección unitaria por la fuerza (con zona muerta del 12%).
inline void stick_value(const Layout& L, float x, float y, int32_t* out_x, int32_t* out_y) {
    constexpr float kDead = 0.12f;
    const float dx = (x - L.stick_x) / L.stick_r, dy = (y - L.stick_y) / L.stick_r;
    const float len = std::sqrt(dx * dx + dy * dy);
    *out_x = *out_y = 0;
    if (len <= kDead) return;
    const float strength = ((len > 1.0f ? 1.0f : len) - kDead) / (1.0f - kDead);
    const float ux = dx / len, uy = dy / len;  // len > kDead > 0, así que no hay división entre cero
    *out_x = static_cast<int32_t>(std::lround(ux * strength * 32767.0f));
    *out_y = static_cast<int32_t>(std::lround(-uy * strength * 32767.0f));
}

// Sigue qué dedo mueve el stick: el primero que cae dentro de su zona, mientras siga apoyado.
class Tracker {
public:
    State update(const Layout& L, const Pointer* p, int n) {
        bool alive = false;
        for (int i = 0; i < n; i++)
            if (p[i].id == stick_id_) alive = true;
        if (!alive) stick_id_ = -1;

        State s;
        for (int i = 0; i < n; i++) {
            if (p[i].id == stick_id_) continue;
            if (stick_id_ == -1 && in_stick_zone(L, p[i].x, p[i].y)) {
                stick_id_ = p[i].id;
                continue;
            }
            s.buttons |= button_at(L, p[i].x, p[i].y);
        }
        for (int i = 0; i < n; i++) {
            if (p[i].id == stick_id_) {
                stick_value(L, p[i].x, p[i].y, &s.lx, &s.ly);
                break;
            }
        }
        return s;
    }

    void reset() { stick_id_ = -1; }

private:
    int32_t stick_id_ = -1;
};

}  // namespace pad
