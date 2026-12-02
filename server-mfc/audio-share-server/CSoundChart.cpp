#include "pch.h"
#include "CSoundChart.h"

#include <algorithm>
#include <cmath>
#include <vector>

CSoundChart::CSoundChart() = default;
CSoundChart::~CSoundChart() = default;

BEGIN_MESSAGE_MAP(CSoundChart, CWnd)
    ON_WM_CREATE()
    ON_WM_DESTROY()
    ON_WM_TIMER()
    ON_WM_PAINT()
    ON_WM_ERASEBKGND()
END_MESSAGE_MAP()

BOOL CSoundChart::CreateFromPlaceholder(UINT nPlaceholderID, CWnd* pParent, sound_meter::channel& channel)
{
    m_pChannel = &channel;

    CWnd* pPlaceholder = pParent->GetDlgItem(nPlaceholderID);
    if (pPlaceholder == nullptr) {
        return FALSE;
    }
    CRect rect;
    pPlaceholder->GetWindowRect(&rect);
    pParent->ScreenToClient(&rect);
    pPlaceholder->DestroyWindow();

    LPCTSTR lpszClass = AfxRegisterWndClass(
        CS_HREDRAW | CS_VREDRAW,
        ::LoadCursorW(nullptr, IDC_ARROW),
        (HBRUSH)::GetStockObject(BLACK_BRUSH),
        nullptr);

    return CreateEx(0, lpszClass, L"", WS_CHILD | WS_VISIBLE | WS_CLIPSIBLINGS,
                    rect, pParent, nPlaceholderID);
}

int CSoundChart::OnCreate(LPCREATESTRUCT lpCreateStruct)
{
    if (CWnd::OnCreate(lpCreateStruct) == -1) {
        return -1;
    }
    SetTimer(TIMER_REDRAW, 33, nullptr);
    return 0;
}

void CSoundChart::OnDestroy()
{
    KillTimer(TIMER_REDRAW);
    CWnd::OnDestroy();
}

void CSoundChart::OnTimer(UINT_PTR nIDEvent)
{
    if (nIDEvent == TIMER_REDRAW && IsWindowVisible()) {
        InvalidateRect(nullptr, FALSE);
    }
    CWnd::OnTimer(nIDEvent);
}

BOOL CSoundChart::OnEraseBkgnd(CDC* /*pDC*/)
{
    return TRUE; // fully repainted in OnPaint, avoid flicker
}

void CSoundChart::OnPaint()
{
    CPaintDC dc(this);
    CRect rect;
    GetClientRect(&rect);

    // Double buffer: the chart repaints 30 times per second.
    CDC memDC;
    memDC.CreateCompatibleDC(&dc);
    CBitmap bitmap;
    bitmap.CreateCompatibleBitmap(&dc, rect.Width(), rect.Height());
    auto pOldBitmap = memDC.SelectObject(&bitmap);

    DrawChart(&memDC, rect);

    dc.BitBlt(0, 0, rect.Width(), rect.Height(), &memDC, 0, 0, SRCCOPY);
    memDC.SelectObject(pOldBitmap);
}

void CSoundChart::DrawChart(CDC* pDC, const CRect& rect)
{
    const int w = rect.Width();
    const int h = rect.Height();
    if (w <= 4 || h <= 4 || m_pChannel == nullptr) {
        return;
    }

    const COLORREF bg = RGB(16, 20, 24);
    const COLORREF grid = RGB(38, 46, 54);
    pDC->FillSolidRect(&rect, bg);

    // One vertical grid line per second (30 points per second).
    CPen gridPen(PS_SOLID, 1, grid);
    auto pOldPen = pDC->SelectObject(&gridPen);
    const int points_per_sec = 30;
    const int capacity = 300;
    const double step = (double)(w - 1) / (capacity - 1);
    for (int s = 1; s < capacity / points_per_sec; ++s) {
        int x = w - 1 - (int)(s * points_per_sec * step);
        pDC->MoveTo(x, 0);
        pDC->LineTo(x, h);
    }
    pDC->SelectObject(pOldPen);

    auto points = m_pChannel->snapshot(capacity);
    if (points.size() < 2) {
        // Idle baseline.
        CPen basePen(PS_SOLID, 1, grid);
        pOldPen = pDC->SelectObject(&basePen);
        pDC->MoveTo(0, h - 2);
        pDC->LineTo(w, h - 2);
        pDC->SelectObject(pOldPen);
        return;
    }

    // Adaptive loudness range: the observed signal fills the chart height.
    float lo = 0.0f, hi = -100.0f;
    float pitch_lo = 1e9f, pitch_hi = 0.0f;
    for (auto& p : points) {
        lo = (std::min)(lo, p.db);
        hi = (std::max)(hi, p.db);
        if (p.pitch > 0.0f) {
            pitch_lo = (std::min)(pitch_lo, p.pitch);
            pitch_hi = (std::max)(pitch_hi, p.pitch);
        }
    }
    lo = (std::min)(lo, hi - 12.0f); // keep at least 12 dB of span
    lo -= 2.0f;
    hi += 2.0f;
    const float db_span = hi - lo;

    const bool has_pitch = pitch_hi > 0.0f;
    if (has_pitch && pitch_hi - pitch_lo < 1.0f) {
        // A steady tone: centre it in the colour range.
        pitch_lo -= 30.0f;
        pitch_hi += 30.0f;
    }
    const float pitch_span = (std::max)(1.0f, pitch_hi - pitch_lo);

    auto y_of = [&](float db) {
        float t = (db - lo) / db_span;
        t = std::clamp(t, 0.0f, 1.0f);
        return (int)((h - 3) - t * (h - 6)) + 1;
    };
    auto color_of = [&](float pitch) -> COLORREF {
        if (pitch <= 0.0f || !has_pitch) {
            return RGB(128, 138, 148); // unvoiced: neutral grey
        }
        float t = std::clamp((pitch - pitch_lo) / pitch_span, 0.0f, 1.0f);
        // HSV hue 240 (blue, low) -> 0 (red, high), full saturation.
        float hue = 240.0f * (1.0f - t);
        float c = 1.0f, x = c * (1.0f - std::fabs(std::fmod(hue / 60.0f, 2.0f) - 1.0f));
        float r = 0, g = 0, b = 0;
        int sector = (int)(hue / 60.0f) % 6;
        switch (sector) {
        case 0: r = c; g = x; break;
        case 1: r = x; g = c; break;
        case 2: g = c; b = x; break;
        case 3: g = x; b = c; break;
        case 4: r = x; b = c; break;
        default: r = c; b = x; break;
        }
        return RGB((int)(r * 255), (int)(g * 255), (int)(b * 255));
    };

    const int n = (int)points.size();
    const int x0 = w - 1 - (int)((n - 1) * step);
    for (int i = 1; i < n; ++i) {
        int xa = x0 + (int)((i - 1) * step);
        int xb = x0 + (int)(i * step);
        int ya = y_of(points[i - 1].db);
        int yb = y_of(points[i].db);
        CPen pen(PS_SOLID, 2, color_of(points[i].pitch));
        pOldPen = pDC->SelectObject(&pen);
        pDC->MoveTo(xa, ya);
        pDC->LineTo(xb, yb);
        pDC->SelectObject(pOldPen);
    }

    // Current values in the top-right corner.
    auto& last = points.back();
    CString text;
    if (last.pitch > 0.0f) {
        text.Format(L"%.0f dB  %.0f Hz", last.db, last.pitch);
    } else {
        text.Format(L"%.0f dB", last.db);
    }
    pDC->SetBkMode(TRANSPARENT);
    pDC->SetTextColor(RGB(170, 180, 190));
    CFont font;
    font.CreatePointFont(75, L"Segoe UI");
    auto pOldFont = pDC->SelectObject(&font);
    CRect textRect(0, 1, w - 4, 14);
    pDC->DrawTextW(text, &textRect, DT_RIGHT | DT_TOP | DT_SINGLELINE);
    pDC->SelectObject(pOldFont);
}
