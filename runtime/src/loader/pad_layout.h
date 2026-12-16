#pragma once
// Mando de pantalla: dónde está cada botón y el stick, y qué botones pulsa cada dedo. No depende de Android, así que se
// prueba en el PC. Las medidas son las mismas que dibuja GameActivity.java: si cambias una, cambia la otra.
// Los bits son los de nn::hid::NpadButton (kA = bit 0, kB = 1, …), los mismos que kA, kB… de android_main.cpp.

#include <cmath>
#include <cstdint>

namespace pad {

constexpr uint64_t kA = 1ull << 0, kB = 1ull << 1, kX = 1ull << 2, kY = 1ull << 3;
constexpr uint64_t kL = 1ull << 6, kR = 1ull << 7, kPlus = 1ull << 10, kMinus = 1ull << 11;
constexpr uint64_t kStickL = 1ull << 4, kStickR = 1ull << 5, kZL = 1ull << 8, kZR = 1ull << 9;
constexpr uint64_t kLeft = 1ull << 12, kUp = 1ull << 13, kRight = 1ull << 14, kDown = 1ull << 15;

struct Button {
    uint64_t bit;
    float cx, cy, r;
};

struct Layout {
    float stick_x, stick_y, stick_r;
    Button buttons[18];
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

// Layout tomado de la pantalla de edición de otra app de mandos (la posición por defecto de sus botones), pasado a
// fracciones de la pantalla: x respecto al ancho, y respecto a la altura. Los radios son fracciones de la altura.
inline Layout make_layout(int w, int h) {
    Layout L{};
    const float W = static_cast<float>(w), H = static_cast<float>(h);
    L.stick_x = W * 0.150f;
    L.stick_y = H * 0.759f;
    L.stick_r = H * 0.120f;
    // Cruceta (centro y brazos) y botones de cara (centro y brazos).
    const float dx = W * 0.149f, dy = H * 0.424f, arm = H * 0.113f, rd = H * 0.048f;
    const float fx = W * 0.869f, fy = H * 0.763f, farm = H * 0.144f, rf = H * 0.069f;
    const float rs = H * 0.054f;  // L, R, ZL, ZR
    const Button list[18] = {
            {kUp, dx, dy - arm, rd},         {kDown, dx, dy + arm, rd},         {kLeft, dx - arm, dy, rd},
            {kRight, dx + arm, dy, rd},      {kA, fx + farm, fy, rf},           {kB, fx, fy + farm, rf},
            {kX, fx, fy - farm, rf},         {kY, fx - farm, fy, rf},           {kL, W * 0.055f, H * 0.080f, rs},
            {kR, W * 0.945f, H * 0.080f, rs}, {kMinus, W * 0.589f, H * 0.886f, H * 0.046f},
            {kPlus, W * 0.652f, H * 0.886f, H * 0.046f},
            {kZL, W * 0.290f, H * 0.189f, rs}, {kZR, W * 0.746f, H * 0.887f, rs},
            {kStickL, W * 0.055f, H * 0.580f, H * 0.048f}, {kStickR, W * 0.858f, H * 0.252f, H * 0.048f},
    };
    for (int i = 0; i < 16; i++) L.buttons[i] = list[i];
    L.count = 16;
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
