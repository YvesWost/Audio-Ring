// ServerDialog.cpp : implementation file
//

#include "pch.h"
#include "CServerTabPanel.h"
#include "resource.h"
#include "audio_manager.hpp"
#include "network_manager.hpp"
#include "AudioShareServer.h"

#include <vector>

// CServerTabPanel dialog

IMPLEMENT_DYNAMIC(CServerTabPanel, CTabPanel)

CServerTabPanel::CServerTabPanel(CWnd* pParent)
    : CTabPanel(IDD_SERVER, IDS_SERVER, pParent)
    , m_bStarted(false)
{
}

CServerTabPanel::~CServerTabPanel()
{
}

void CServerTabPanel::SwitchServer()
{
    m_buttonServer.PostMessageW(BM_CLICK);
}

bool CServerTabPanel::IsRunning()
{
    return m_bStarted;
}

void CServerTabPanel::DoDataExchange(CDataExchange* pDX)
{
    CDialogEx::DoDataExchange(pDX);
    DDX_Control(pDX, IDC_COMBO_HOST, m_comboBoxHost);
    DDX_Control(pDX, IDC_EDIT_PORT, m_editPort);
    DDX_Control(pDX, IDC_EDIT_PEER_HOST, m_editPeerHost);
    DDX_Control(pDX, IDC_EDIT_PEER_PORT, m_editPeerPort);
    DDX_Control(pDX, IDC_COMBO_AUDIO_ENDPOINT, m_comboBoxAudioEndpoint);
    DDX_Control(pDX, IDC_COMBO_PLAYBACK, m_comboBoxPlayback);
    DDX_Control(pDX, IDC_COMBO_SOURCE_TYPE, m_comboBoxSourceType);
    DDX_Control(pDX, IDC_RADIO_MODE_LISTEN, m_radioListen);
    DDX_Control(pDX, IDC_RADIO_MODE_CONNECT, m_radioConnect);
    DDX_Control(pDX, IDC_CHECK_RECV, m_checkRecv);
    DDX_Control(pDX, IDC_STATIC_STATUS, m_staticStatus);
    DDX_Control(pDX, IDC_BUTTON_SERVER, m_buttonServer);
    DDX_Control(pDX, IDC_BUTTON_RESET, m_buttonReset);
    DDX_Control(pDX, IDC_COMBO_ENCODING, m_comboEncoding);
    DDX_Control(pDX, IDC_BUTTON_SOUND_PANEL, m_buttonSoundPanel);
    DDX_Control(pDX, IDC_EDIT_MTU, m_editMtu);
}


BEGIN_MESSAGE_MAP(CServerTabPanel, CTabPanel)
    ON_BN_CLICKED(IDC_BUTTON_SERVER, &CServerTabPanel::OnBnClickedStartServer)
    ON_BN_CLICKED(IDC_BUTTON_RESET, &CServerTabPanel::OnBnClickedButtonReset)
    ON_BN_CLICKED(IDC_BUTTON_SOUND_PANEL, &CServerTabPanel::OnBnClickedButtonSoundPanel)
    ON_BN_CLICKED(IDC_RADIO_MODE_LISTEN, &CServerTabPanel::OnBnClickedMode)
    ON_BN_CLICKED(IDC_RADIO_MODE_CONNECT, &CServerTabPanel::OnBnClickedMode)
    ON_CBN_SELCHANGE(IDC_COMBO_SOURCE_TYPE, &CServerTabPanel::OnCbnSelchangeSourceType)
    ON_WM_TIMER()
    ON_WM_DESTROY()
END_MESSAGE_MAP()


// CServerTabPanel message handlers

BOOL CServerTabPanel::OnInitDialog()
{
    CDialogEx::OnInitDialog();

    m_editPort.SetLimitText(5);
    m_editPeerPort.SetLimitText(5);
    m_editMtu.SetLimitText(4);

    // create managers before filling device lists
    m_audio_manager = std::make_shared<audio_manager>();
    m_network_manager = std::make_shared<network_manager>(m_audio_manager);

    // init controls data
    this->OnBnClickedButtonReset();

    SetTimer(1, 1000, nullptr);
    UpdateServerButton();
    UpdateStatusText();

    auto nWhenAppStart = theApp.GetProfileIntW(L"App Settings", L"WhenAppStart", 0);
    if (nWhenAppStart == 1 || nWhenAppStart == 2 && theApp.GetProfileIntW(L"App", L"Running", false)) {
        m_buttonServer.PostMessageW(BM_CLICK);
    }

    return TRUE;  // return TRUE unless you set the focus to a control
    // EXCEPTION: OCX Property Pages should return FALSE
}

bool CServerTabPanel::IsConnectMode() const
{
    return m_radioConnect.GetCheck() == BST_CHECKED;
}

void CServerTabPanel::UpdateModeControls()
{
    bool connect = IsConnectMode();
    m_comboBoxHost.EnableWindow(!connect && !m_bStarted);
    m_editPort.EnableWindow(!connect && !m_bStarted);
    m_editPeerHost.EnableWindow(connect && !m_bStarted);
    m_editPeerPort.EnableWindow(connect && !m_bStarted);
}

void CServerTabPanel::OnBnClickedMode()
{
    UpdateModeControls();
    UpdateServerButton();
    UpdateStatusText();
}

void CServerTabPanel::FillEndpointList()
{
    CString defaultString;
    (void)defaultString.LoadStringW(IDS_DEFAULT);

    for (int nIndex = m_comboBoxAudioEndpoint.GetCount() - 1; nIndex >= 0; --nIndex) {
        free(m_comboBoxAudioEndpoint.GetItemDataPtr(nIndex));
    }
    m_comboBoxAudioEndpoint.ResetContent();

    // Source type: 0 = system audio (loopback), 1 = microphone / recording
    // device, 2 = off (receive only).
    int nSource = 0;
    if (m_comboBoxSourceType.GetCurSel() != CB_ERR) {
        nSource = (int)m_comboBoxSourceType.GetItemData(m_comboBoxSourceType.GetCurSel());
    }
    if (nSource == 2) {
        m_comboBoxAudioEndpoint.EnableWindow(FALSE);
        return;
    }
    m_comboBoxAudioEndpoint.EnableWindow(!m_bStarted);

    auto nDefaultIndex = m_comboBoxAudioEndpoint.AddString(defaultString);
    m_comboBoxAudioEndpoint.SetItemDataPtr(nDefaultIndex, _wcsdup(L"default"));

    audio_manager::endpoint_list_t endpoint_list = m_audio_manager->get_endpoint_list();
    for (auto&& [id, name] : endpoint_list) {
        bool is_capture = id.rfind("capture:", 0) == 0;
        if ((nSource == 1) != is_capture) {
            continue; // show only endpoints matching the selected source type
        }
        int nIndex = m_comboBoxAudioEndpoint.AddString(mbs_to_wchars(name).c_str());
        m_comboBoxAudioEndpoint.SetItemDataPtr(nIndex, _wcsdup(mbs_to_wchars(id).c_str()));
    }

    auto configEndpoint = theApp.GetProfileStringW(L"Capture", L"endpoint", L"default");
    for (int nIndex = 0; nIndex < m_comboBoxAudioEndpoint.GetCount(); ++nIndex) {
        if (configEndpoint == (LPCWSTR)m_comboBoxAudioEndpoint.GetItemDataPtr(nIndex)) {
            m_comboBoxAudioEndpoint.SetCurSel(nIndex);
            break;
        }
    }
    if (m_comboBoxAudioEndpoint.GetCurSel() == CB_ERR) {
        m_comboBoxAudioEndpoint.SetCurSel(nDefaultIndex);
    }
}

void CServerTabPanel::OnCbnSelchangeSourceType()
{
    FillEndpointList();
}

void CServerTabPanel::OnBnClickedButtonReset()
{
    // host list
    {
        m_comboBoxHost.ResetContent();
        auto address_list = network_manager::get_address_list();
        // 0.0.0.0 listens on every interface, which is what a virtual LAN
        // (Tailscale / ZeroTier / WireGuard) needs; a single LAN address would
        // not accept traffic arriving through the tunnel adapter.
        m_comboBoxHost.AddString(L"0.0.0.0");
        for (auto address : address_list) {
            auto nIndex = m_comboBoxHost.AddString(mbs_to_wchars(address).c_str());
        }
        auto default_address = network_manager::get_default_address();
        auto configHost = theApp.GetProfileStringW(L"Network", L"host", default_address.empty() ? nullptr : mbs_to_wchars(default_address).c_str());
        m_comboBoxHost.SetWindowTextW(configHost);
    }

    // port
    {
        m_editPort.SetWindowTextW(theApp.GetProfileStringW(L"Network", L"port", L"65530"));
    }

    // peer address (connect mode)
    {
        m_editPeerHost.SetWindowTextW(theApp.GetProfileStringW(L"Network", L"peer_host", L""));
        m_editPeerPort.SetWindowTextW(theApp.GetProfileStringW(L"Network", L"peer_port", L"65530"));
    }

    // mtu
    {
        m_editMtu.SetWindowTextW(theApp.GetProfileStringW(L"Network", L"mtu", L"1280"));
    }

    // mode: 0 = listen, 1 = connect
    {
        auto mode = theApp.GetProfileIntW(L"Network", L"mode", 0);
        m_radioListen.SetCheck(mode == 0 ? BST_CHECKED : BST_UNCHECKED);
        m_radioConnect.SetCheck(mode == 1 ? BST_CHECKED : BST_UNCHECKED);
        UpdateModeControls();
    }

    // source type
    {
        m_comboBoxSourceType.ResetContent();
        CString label;
        label.LoadStringW(IDS_SOURCE_LOOPBACK);
        int nIndex = m_comboBoxSourceType.AddString(label);
        m_comboBoxSourceType.SetItemData(nIndex, 0);
        label.LoadStringW(IDS_SOURCE_MIC);
        nIndex = m_comboBoxSourceType.AddString(label);
        m_comboBoxSourceType.SetItemData(nIndex, 1);
        label.LoadStringW(IDS_SOURCE_OFF);
        nIndex = m_comboBoxSourceType.AddString(label);
        m_comboBoxSourceType.SetItemData(nIndex, 2);
        auto source = theApp.GetProfileIntW(L"Capture", L"source", 0);
        int sel = 0;
        for (int i = 0; i < m_comboBoxSourceType.GetCount(); ++i) {
            if ((int)m_comboBoxSourceType.GetItemData(i) == source) {
                sel = i;
                break;
            }
        }
        m_comboBoxSourceType.SetCurSel(sel);
    }

    // audio endpoint list (filtered by source type)
    FillEndpointList();

    CString defaultString;
    (void)defaultString.LoadStringW(IDS_DEFAULT);

    // playback device list (peer -> this PC)
    {
        for (int nIndex = m_comboBoxPlayback.GetCount() - 1; nIndex >= 0; --nIndex) {
            free(m_comboBoxPlayback.GetItemDataPtr(nIndex));
        }
        m_comboBoxPlayback.ResetContent();

        int nDefaultIndex = m_comboBoxPlayback.AddString(defaultString);
        m_comboBoxPlayback.SetItemDataPtr(nDefaultIndex, _wcsdup(L"default"));

        auto endpoint_list = m_audio_manager->get_endpoint_list();
        for (auto&& [id, name] : endpoint_list) {
            // capture: entries are recording devices, not usable for playback
            if (id.rfind("capture:", 0) == 0) {
                continue;
            }
            int nIndex = m_comboBoxPlayback.AddString(mbs_to_wchars(name).c_str());
            m_comboBoxPlayback.SetItemDataPtr(nIndex, _wcsdup(mbs_to_wchars(id).c_str()));
        }

        auto configPlayback = theApp.GetProfileStringW(L"Network", L"playback", L"default");
        for (int nIndex = 0; nIndex < m_comboBoxPlayback.GetCount(); ++nIndex) {
            if (configPlayback == (LPCWSTR)m_comboBoxPlayback.GetItemDataPtr(nIndex)) {
                m_comboBoxPlayback.SetCurSel(nIndex);
                break;
            }
        }
        if (m_comboBoxPlayback.GetCurSel() == CB_ERR) {
            m_comboBoxPlayback.SetCurSel(nDefaultIndex);
        }
    }

    // receive switch
    {
        m_checkRecv.SetCheck(theApp.GetProfileIntW(L"Playback", L"enabled", 1) ? BST_CHECKED : BST_UNCHECKED);
    }

    // encoding list
    {
        m_comboEncoding.ResetContent();
        using encoding_t = audio_manager::encoding_t;
        std::vector<std::pair<encoding_t, std::wstring>> array = {
            { encoding_t::encoding_default, L"Default (16 bit integer PCM)" },
            { encoding_t::encoding_f32, L"32 bit floating-point PCM" },
            { encoding_t::encoding_s8, L"8 bit integer PCM" },
            { encoding_t::encoding_s16, L"16 bit integer PCM" },
            { encoding_t::encoding_s24, L"24 bit integer PCM" },
            { encoding_t::encoding_s32, L"32 bit integer PCM" },
        };
        for (auto&& [encoding, name] : array) {
            auto nIndex = m_comboEncoding.AddString(name.c_str());
            m_comboEncoding.SetItemData(nIndex, (int)encoding);
        }

        // select
        auto configEncoding = (encoding_t)theApp.GetProfileIntW(L"Capture", L"encoding", (int)encoding_t::encoding_default);
        for (int nIndex = 0; nIndex < m_comboEncoding.GetCount(); ++nIndex) {
            if (configEncoding == (encoding_t)m_comboEncoding.GetItemData(nIndex)) {
                m_comboEncoding.SetCurSel(nIndex);
                break;
            }
        }
        if (m_comboEncoding.GetCurSel() == CB_ERR) {
            theApp.WriteProfileInt(L"Capture", L"encoding", (int)encoding_t::encoding_default);
            m_comboEncoding.SetCurSel(0);
        }
    }
}

void CServerTabPanel::OnBnClickedStartServer()
{
    if (!m_network_manager) {
        AfxMessageBox(L"network_manager is nullptr", MB_OK | MB_ICONSTOP);
        EndDialog(-1);
        return;
    }

    if (!IsRunning()) {
        int nSource = 0;
        if (m_comboBoxSourceType.GetCurSel() != CB_ERR) {
            nSource = (int)m_comboBoxSourceType.GetItemData(m_comboBoxSourceType.GetCurSel());
        }
        bool sendEnabled = nSource != 2;

        if (sendEnabled) {
            if (m_comboBoxAudioEndpoint.GetCount() == 1) {
                AfxMessageBox(IDS_NO_ENDPOINT, MB_OK | MB_ICONSTOP);
                return;
            }
            if (m_comboBoxAudioEndpoint.GetCurSel() == CB_ERR) {
                AfxMessageBox(IDS_NO_SELECTED_ENDPOINT, MB_OK | MB_ICONSTOP);
                return;
            }
        }

        CString host_str, port_str, mtu_str, peer_host_str, peer_port_str;
        m_comboBoxHost.GetWindowTextW(host_str);
        m_editPort.GetWindowTextW(port_str);
        m_editMtu.GetWindowTextW(mtu_str);
        m_editPeerHost.GetWindowTextW(peer_host_str);
        m_editPeerPort.GetWindowTextW(peer_port_str);
        std::string host = wchars_to_mbs(host_str.GetString());
        std::uint16_t port = std::stoi(wchars_to_mbs(port_str.GetString()));
        int mtu = _wtoi(mtu_str.GetString());
        if (mtu < 576 || mtu > 9000) {
            AfxMessageBox(L"MTU must be in range 576..9000", MB_OK | MB_ICONSTOP);
            m_editMtu.SetFocus();
            return;
        }

        bool connectMode = IsConnectMode();
        std::string peerHost = wchars_to_mbs(peer_host_str.GetString());
        if (connectMode && peerHost.empty()) {
            AfxMessageBox(IDS_ENTER_PEER, MB_OK | MB_ICONSTOP);
            m_editPeerHost.SetFocus();
            return;
        }

        // start
        EnableInputControls(false);
        m_buttonServer.EnableWindow(false);

        audio_manager::playback_config playback_config;
        if (m_comboBoxPlayback.GetCurSel() != CB_ERR) {
            playback_config.endpoint_id = wchars_to_mbs((LPCWSTR)m_comboBoxPlayback.GetItemDataPtr(m_comboBoxPlayback.GetCurSel()));
        }
        m_audio_manager->set_playback_config(playback_config);
        theApp.WriteProfileStringW(L"Network", L"playback", mbs_to_wchars(playback_config.endpoint_id).c_str());

        network_manager::run_config config;
        config.mtu = mtu;
        config.send_enabled = sendEnabled;
        config.recv_enabled = m_checkRecv.GetCheck() == BST_CHECKED;
        if (sendEnabled) {
            config.capture.endpoint_id = wchars_to_mbs((LPCWSTR)m_comboBoxAudioEndpoint.GetItemDataPtr(m_comboBoxAudioEndpoint.GetCurSel()));
            config.capture.encoding = (audio_manager::encoding_t)m_comboEncoding.GetItemData(m_comboEncoding.GetCurSel());
            config.capture.source = nSource == 1 ? audio_manager::source_t::device : audio_manager::source_t::loopback;
        }

        try {
            if (connectMode) {
                std::uint16_t peerPort = std::stoi(wchars_to_mbs(peer_port_str.GetString()));
                m_network_manager->start_connect(peerHost, peerPort, config);
            } else {
                m_network_manager->start_listen(host, port, config);
            }
        }
        catch (std::exception& e) {
            AfxMessageBox(CString(e.what()), MB_OK | MB_ICONSTOP);
            m_bStarted = false; // reset before re-evaluating control states
            EnableInputControls(true);
            m_buttonServer.EnableWindow(true);
            UpdateServerButton();
            m_buttonServer.SetFocus();
            return;
        }

        m_buttonServer.EnableWindow(true);
        m_bStarted = true;
        UpdateServerButton();
        m_buttonServer.SetFocus();
        theApp.WriteProfileInt(L"Network", L"mode", connectMode ? 1 : 0);
        theApp.WriteProfileStringW(L"Network", L"host", host_str);
        theApp.WriteProfileStringW(L"Network", L"port", port_str);
        theApp.WriteProfileStringW(L"Network", L"peer_host", peer_host_str);
        theApp.WriteProfileStringW(L"Network", L"peer_port", peer_port_str);
        theApp.WriteProfileStringW(L"Network", L"mtu", mtu_str);
        theApp.WriteProfileInt(L"Capture", L"source", nSource);
        if (sendEnabled) {
            theApp.WriteProfileStringW(L"Capture", L"endpoint", mbs_to_wchars(config.capture.endpoint_id).c_str());
            theApp.WriteProfileInt(L"Capture", L"encoding", (int)config.capture.encoding);
        }
        theApp.WriteProfileInt(L"Playback", L"enabled", config.recv_enabled ? 1 : 0);
        theApp.WriteProfileInt(L"App", L"Running", true);
        m_bStarted = true;
        UpdateStatusText();
    }
    else {
        // stop
        m_buttonServer.EnableWindow(false);
        m_network_manager->stop();
        // Must fall before EnableInputControls(): UpdateModeControls() reads
        // m_bStarted to decide which address fields become editable again.
        m_bStarted = false;
        EnableInputControls(true);
        m_buttonServer.EnableWindow(true);
        UpdateServerButton();
        m_buttonServer.SetFocus();
        theApp.WriteProfileInt(L"App", L"Running", false);
        UpdateStatusText();
    }
}

void CServerTabPanel::EnableInputControls(bool bEnable)
{
    m_editMtu.EnableWindow(bEnable);
    m_comboBoxAudioEndpoint.EnableWindow(bEnable);
    m_comboBoxPlayback.EnableWindow(bEnable);
    m_comboBoxSourceType.EnableWindow(bEnable);
    m_radioListen.EnableWindow(bEnable);
    m_radioConnect.EnableWindow(bEnable);
    m_checkRecv.EnableWindow(bEnable);
    m_buttonReset.EnableWindow(bEnable);
    m_comboEncoding.EnableWindow(bEnable);
    m_buttonSoundPanel.EnableWindow(bEnable);
    UpdateModeControls();
}

void CServerTabPanel::UpdateStatusText()
{
    if (!m_staticStatus.GetSafeHwnd()) {
        return;
    }

    CString s;
    if (!m_bStarted || !m_network_manager) {
        s.LoadStringW(IDS_STATUS_IDLE);
        m_staticStatus.SetWindowTextW(s);
        return;
    }

    int nPeers = m_network_manager->session_count();
    CString strConnected, strConnecting, strListening, strDial;
    strConnected.LoadStringW(IDS_STATUS_CONNECTED);
    strConnecting.LoadStringW(IDS_STATUS_CONNECTING);
    strListening.LoadStringW(IDS_STATUS_LISTENING);
    strDial.LoadStringW(IDS_PEERS_DIAL);

    if (m_network_manager->is_dialer()) {
        // One peer per dialer: either we are still dialing or the link is up.
        CString peerHost, peerPort;
        m_editPeerHost.GetWindowTextW(peerHost);
        m_editPeerPort.GetWindowTextW(peerPort);
        s.Format(L"%s  %s:%s", (nPeers > 0 ? strConnected : strConnecting).GetString(),
                 peerHost.GetString(), peerPort.GetString());
        if (nPeers > 0) {
            s.AppendFormat(L"  (%d)", nPeers);
        }
    } else {
        // Listeners must tell the phone what to type, so list real addresses
        // instead of the 0.0.0.0 bind address.
        CString port;
        m_editPort.GetWindowTextW(port);
        s.Format(L"%s  %s  |  %s %s  |  %s %d", strListening.GetString(), port.GetString(),
                 strDial.GetString(), DialableAddressList().GetString(), strConnected.GetString(), nPeers);
    }
    m_staticStatus.SetWindowTextW(s);
}

CString CServerTabPanel::DialableAddressList()
{
    CString host;
    m_comboBoxHost.GetWindowTextW(host);

    std::vector<CString> list;
    auto push_unique = [&list](const CString& item) {
        for (auto&& exist : list) {
            if (exist == item) {
                return;
            }
        }
        list.push_back(item);
    };

    if (!host.IsEmpty() && host != L"0.0.0.0") {
        push_unique(host);
    } else {
        auto default_address = network_manager::get_default_address();
        if (!default_address.empty()) {
            push_unique(mbs_to_wchars(default_address).c_str());
        }
        for (auto&& address : network_manager::get_address_list()) {
            // loopback and link-local addresses are not reachable from a peer
            if (address.rfind("127.", 0) == 0 || address.rfind("169.254.", 0) == 0) {
                continue;
            }
            push_unique(mbs_to_wchars(address).c_str());
        }
    }

    if (list.empty()) {
        return host.IsEmpty() ? CString(L"?") : host;
    }

    CString s = list[0];
    if (list.size() > 1) {
        s += L", " + list[1];
    }
    if (list.size() > 2) {
        s.AppendFormat(L" (+%d)", (int)list.size() - 2);
    }
    return s;
}

CString CServerTabPanel::StartButtonText()
{
    CString s;
    if (m_bStarted) {
        s.LoadStringW(IDS_STOP_SERVER);
    } else {
        s.LoadStringW(IsConnectMode() ? IDS_START_CONNECT : IDS_START_LISTEN);
    }
    return s;
}

void CServerTabPanel::UpdateServerButton()
{
    if (!m_buttonServer.GetSafeHwnd()) {
        return;
    }
    m_buttonServer.SetWindowTextW(StartButtonText());
}

void CServerTabPanel::OnTimer(UINT_PTR nIDEvent)
{
    if (nIDEvent == 1) {
        UpdateStatusText();
    }
    CDialogEx::OnTimer(nIDEvent);
}

void CServerTabPanel::OnDestroy()
{
    KillTimer(1);
    CDialogEx::OnDestroy();
}

void CServerTabPanel::OnBnClickedButtonSoundPanel()
{
    STARTUPINFO si{};
    PROCESS_INFORMATION pi{};

    LPWSTR lpCommandLine = _wcsdup(L"control.exe /name Microsoft.Sound");
    auto hr = CreateProcessW(nullptr, lpCommandLine, nullptr, nullptr, false, 0, nullptr, nullptr, &si, &pi);
    
    WaitForSingleObject(pi.hProcess, INFINITE);

    CloseHandle(pi.hProcess);
    CloseHandle(pi.hThread);

    free(lpCommandLine);
}