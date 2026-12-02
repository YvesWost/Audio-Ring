#pragma once

#include "sound_meter.hpp"

// Scrolling "sound string" chart: the curve moves left as time passes and
// new samples appear on the right. Height encodes loudness (dB, adaptive
// range so the signal fills the chart), line colour encodes pitch (hue from
// blue = low to red = high, adaptive so the observed pitch span covers the
// whole colour range). The x axis is time (~10 s window).
class CSoundChart : public CWnd {
public:
    CSoundChart();
    virtual ~CSoundChart();

    // Replaces the placeholder control with the chart window.
    BOOL CreateFromPlaceholder(UINT nPlaceholderID, CWnd* pParent, sound_meter::channel& channel);

protected:
    DECLARE_MESSAGE_MAP()
    afx_msg int OnCreate(LPCREATESTRUCT lpCreateStruct);
    afx_msg void OnDestroy();
    afx_msg void OnTimer(UINT_PTR nIDEvent);
    afx_msg void OnPaint();
    afx_msg BOOL OnEraseBkgnd(CDC* pDC);

private:
    void DrawChart(CDC* pDC, const CRect& rect);

    sound_meter::channel* m_pChannel = nullptr;
    static constexpr UINT_PTR TIMER_REDRAW = 100;
};
