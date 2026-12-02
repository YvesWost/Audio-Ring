#pragma once
#include <memory>

#include "CTabPanel.h"
#include "CSoundChart.h"

class audio_manager;
class network_manager;

// CServerTabPanel dialog

class CServerTabPanel : public CTabPanel
{
	DECLARE_DYNAMIC(CServerTabPanel)
public:
	CServerTabPanel(CWnd* pParent);
	virtual ~CServerTabPanel();

// Dialog Data
#ifdef AFX_DESIGN_TIME
	enum { IDD = IDD_SERVER };
#endif

public:
	void SwitchServer();
	bool IsRunning();
	CString StartButtonText();

protected:
	virtual void DoDataExchange(CDataExchange* pDX);    // DDX/DDV support

	DECLARE_MESSAGE_MAP()

	virtual BOOL OnInitDialog();
	afx_msg void OnBnClickedButtonReset();
	afx_msg void OnBnClickedStartServer();
	afx_msg void OnBnClickedButtonSoundPanel();
	afx_msg void OnBnClickedMode();
	afx_msg void OnCbnSelchangeSourceType();
	afx_msg void OnTimer(UINT_PTR nIDEvent);
	afx_msg void OnDestroy();
	void EnableInputControls(bool bEnable = true);
	void UpdateModeControls();
	void UpdateStatusText();
	void UpdateServerButton();
	CString DialableAddressList();
	void FillEndpointList();
	bool IsListenChecked() const;
	bool IsConnectChecked() const;

public:
	std::shared_ptr<audio_manager> m_audio_manager;
	std::shared_ptr<network_manager> m_network_manager;
	CComboBox m_comboBoxHost;
	CEdit m_editPort;
	CEdit m_editPeerHost;
	CEdit m_editPeerPort;
	CEdit m_editMtu;
	CComboBox m_comboBoxAudioEndpoint;
	CComboBox m_comboBoxPlayback;
	CComboBox m_comboBoxSourceType;
	CButton m_checkListen;
	CButton m_checkConnect;
	CButton m_checkRecv;
	CStatic m_staticStatus;
	CButton m_buttonServer;
	CButton m_buttonReset;
	CComboBox m_comboEncoding;
	CButton m_buttonSoundPanel;
	CSoundChart m_chartCapture;
	CSoundChart m_chartPlayback;
	bool m_bStarted;
};
