// Pairly Unlock: a Windows credential provider.
//
// It shows nothing and changes nothing on the sign-in screen until the Pairly Remote service hands it a password for
// one sign-in. It then offers a single tile, submits it by itself, reports the result and forgets the password. The
// PIN, password and Windows Hello tiles belong to other providers and are never filtered.

#define WIN32_NO_STATUS
#include <windows.h>
#undef WIN32_NO_STATUS
#include <ntstatus.h>
#define SECURITY_WIN32
#include <initguid.h>
#include <credentialprovider.h>
#include <propkey.h>
#include <ntsecapi.h>
#include <security.h>
#include <wincred.h>
#include <shlwapi.h>
#include <new>
#include <string>
#include <vector>

#pragma comment(lib, "advapi32.lib")
#pragma comment(lib, "credui.lib")
#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "secur32.lib")
#pragma comment(lib, "shlwapi.lib")

// {5B0C4B5E-6C0A-4F0E-9A57-3D3E1C7F2A64}
static const CLSID CLSID_PairlyUnlock = {0x5b0c4b5e, 0x6c0a, 0x4f0e, {0x9a, 0x57, 0x3d, 0x3e, 0x1c, 0x7f, 0x2a, 0x64}};
static const wchar_t PipeName[] = L"\\\\.\\pipe\\Pairly.Unlock";
static const DWORD CredentialLifetimeMs = 30000;

static LONG g_refs = 0;

// A string that is wiped when it goes away.
class Secret {
public:
    Secret() = default;
    Secret(const Secret&) = delete;
    Secret& operator=(const Secret&) = delete;
    ~Secret() { Clear(); }
    void Set(const wchar_t* s) { Clear(); size_t n = wcslen(s) + 1; _b.assign(s, s + n); }
    void Clear() { if (!_b.empty()) SecureZeroMemory(_b.data(), _b.size() * sizeof(wchar_t)); _b.clear(); }
    bool Empty() const { return _b.empty(); }
    PWSTR Data() { return _b.data(); }
private:
    std::vector<wchar_t> _b;
};

class Provider;

// ---------------------------------------------------------------------------------------------------------------------
// The link to the service. The sign-in screen is the client, so a program cannot reach into it.
// Messages are UTF-16, one per pipe message, with fields separated by a zero character.
//   service -> screen:  UNLOCK, account SID, qualified user name, password, and optionally "local" or "connected" to say
//                       how the password is packed instead of going by what Windows says about the account
//   screen -> service:  READY, scenario, session id  |  OFFERED, local or connected  |  SUBMITTED  |  RESULT, status, substatus  |  EXPIRED  |  NOUSER
class Link {
public:
    explicit Link(Provider* owner) : _owner(owner) {}
    HRESULT Start(CREDENTIAL_PROVIDER_USAGE_SCENARIO scenario);
    void Stop();
    void Send(const std::wstring& message);
private:
    static DWORD WINAPI Run(void* self) { static_cast<Link*>(self)->Loop(); return 0; }
    void Loop();
    void Serve(HANDLE pipe);
    static bool ServerIsSystem(HANDLE pipe);
    Provider* _owner;
    CREDENTIAL_PROVIDER_USAGE_SCENARIO _scenario = CPUS_INVALID;
    HANDLE _thread = nullptr, _stop = nullptr, _wake = nullptr;
    SRWLOCK _lock = SRWLOCK_INIT;
    std::vector<std::wstring> _out;
};

// ---------------------------------------------------------------------------------------------------------------------
enum Field { FieldTitle, FieldCount };

class Credential : public ICredentialProviderCredential2 {
public:
    Credential(Provider* owner, CREDENTIAL_PROVIDER_USAGE_SCENARIO scenario, std::wstring sid, std::wstring user, bool local);
    void SetPassword(const wchar_t* p) { _password.Set(p); }
    bool Usable() { return !_password.Empty(); }
    void Forget() { AcquireSRWLockExclusive(&_lock); _password.Clear(); ReleaseSRWLockExclusive(&_lock); }

    IFACEMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        static const QITAB qit[] = {
            QITABENT(Credential, ICredentialProviderCredential), QITABENT(Credential, ICredentialProviderCredential2), {0}};
        return QISearch(this, qit, riid, ppv);
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return InterlockedIncrement(&_ref); }
    IFACEMETHODIMP_(ULONG) Release() override { LONG r = InterlockedDecrement(&_ref); if (!r) delete this; return r; }

    IFACEMETHODIMP Advise(ICredentialProviderCredentialEvents*) override { return S_OK; }
    IFACEMETHODIMP UnAdvise() override { return S_OK; }
    IFACEMETHODIMP SetSelected(BOOL* autoLogon) override { *autoLogon = Usable(); return S_OK; }
    IFACEMETHODIMP SetDeselected() override { return S_OK; }
    IFACEMETHODIMP GetFieldState(DWORD id, CREDENTIAL_PROVIDER_FIELD_STATE* s, CREDENTIAL_PROVIDER_FIELD_INTERACTIVE_STATE* i) override {
        if (id >= FieldCount) return E_INVALIDARG;
        *s = CPFS_DISPLAY_IN_BOTH; *i = CPFIS_NONE; return S_OK;
    }
    IFACEMETHODIMP GetStringValue(DWORD id, PWSTR* v) override { return id < FieldCount ? SHStrDupW(L"Pairly", v) : E_INVALIDARG; }
    IFACEMETHODIMP GetBitmapValue(DWORD, HBITMAP*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetCheckboxValue(DWORD, BOOL*, PWSTR*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetSubmitButtonValue(DWORD, DWORD*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetComboBoxValueCount(DWORD, DWORD*, DWORD*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetComboBoxValueAt(DWORD, DWORD, PWSTR*) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetStringValue(DWORD, PCWSTR) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetCheckboxValue(DWORD, BOOL) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetComboBoxSelectedValue(DWORD, DWORD) override { return E_NOTIMPL; }
    IFACEMETHODIMP CommandLinkClicked(DWORD) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetSerialization(CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE*, CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION*,
                                    PWSTR*, CREDENTIAL_PROVIDER_STATUS_ICON*) override;
    IFACEMETHODIMP ReportResult(NTSTATUS, NTSTATUS, PWSTR*, CREDENTIAL_PROVIDER_STATUS_ICON*) override;
    IFACEMETHODIMP GetUserSid(PWSTR* sid) override {
        *sid = nullptr;
        return _sid.empty() ? S_FALSE : SHStrDupW(_sid.c_str(), sid);
    }
private:
    ~Credential();
    HRESULT PackLocal(CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION*);
    HRESULT PackConnected(CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION*);
    LONG _ref = 1;
    Provider* _owner;
    CREDENTIAL_PROVIDER_USAGE_SCENARIO _scenario;
    std::wstring _sid, _user;
    bool _local;
    Secret _password;
    SRWLOCK _lock = SRWLOCK_INIT;
};

// ---------------------------------------------------------------------------------------------------------------------
class Provider : public ICredentialProvider, public ICredentialProviderSetUserArray {
public:
    Provider() : _link(this) { InterlockedIncrement(&g_refs); }

    IFACEMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        static const QITAB qit[] = {QITABENT(Provider, ICredentialProvider), QITABENT(Provider, ICredentialProviderSetUserArray), {0}};
        return QISearch(this, qit, riid, ppv);
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return InterlockedIncrement(&_ref); }
    IFACEMETHODIMP_(ULONG) Release() override { LONG r = InterlockedDecrement(&_ref); if (!r) delete this; return r; }

    IFACEMETHODIMP SetUsageScenario(CREDENTIAL_PROVIDER_USAGE_SCENARIO s, DWORD) override {
        // Sign-in and unlock only: never admin prompts and never password changes.
        if (s != CPUS_LOGON && s != CPUS_UNLOCK_WORKSTATION) return E_NOTIMPL;
        _scenario = s; return S_OK;
    }
    IFACEMETHODIMP SetSerialization(const CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION*) override { return E_NOTIMPL; }
    IFACEMETHODIMP Advise(ICredentialProviderEvents* events, UINT_PTR context) override {
        AcquireSRWLockExclusive(&_lock);
        _events = events; _events->AddRef(); _context = context;
        ReleaseSRWLockExclusive(&_lock);
        return _link.Start(_scenario);
    }
    IFACEMETHODIMP UnAdvise() override {
        _link.Stop();
        Drop();
        AcquireSRWLockExclusive(&_lock);
        if (_events) { _events->Release(); _events = nullptr; }
        ReleaseSRWLockExclusive(&_lock);
        return S_OK;
    }
    IFACEMETHODIMP GetFieldDescriptorCount(DWORD* count) override { *count = FieldCount; return S_OK; }
    IFACEMETHODIMP GetFieldDescriptorAt(DWORD index, CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR** out) override {
        if (index >= FieldCount) return E_INVALIDARG;
        auto d = static_cast<CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR*>(CoTaskMemAlloc(sizeof(CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR)));
        if (!d) return E_OUTOFMEMORY;
        ZeroMemory(d, sizeof(*d));
        d->dwFieldID = index; d->cpft = CPFT_LARGE_TEXT;
        HRESULT hr = SHStrDupW(L"Pairly", &d->pszLabel);
        if (FAILED(hr)) { CoTaskMemFree(d); return hr; }
        *out = d; return S_OK;
    }
    IFACEMETHODIMP GetCredentialCount(DWORD* count, DWORD* def, BOOL* autoLogon) override {
        AcquireSRWLockShared(&_lock);
        bool ready = _credential && _credential->Usable();
        ReleaseSRWLockShared(&_lock);
        *count = ready ? 1 : 0;
        *def = ready ? 0 : CREDENTIAL_PROVIDER_NO_DEFAULT;
        *autoLogon = ready;
        return S_OK;
    }
    IFACEMETHODIMP GetCredentialAt(DWORD index, ICredentialProviderCredential** out) override {
        *out = nullptr;
        AcquireSRWLockShared(&_lock);
        HRESULT hr = index == 0 && _credential ? _credential->QueryInterface(IID_PPV_ARGS(out)) : E_INVALIDARG;
        ReleaseSRWLockShared(&_lock);
        return hr;
    }
    IFACEMETHODIMP SetUserArray(ICredentialProviderUserArray* users) override {
        AcquireSRWLockExclusive(&_lock);
        if (_users) _users->Release();
        _users = users;
        if (_users) _users->AddRef();
        ReleaseSRWLockExclusive(&_lock);
        return S_OK;
    }

    // From the link thread.
    void Offer(const std::wstring& sid, const std::wstring& fallbackUser, const wchar_t* password, const std::wstring& pack) {
        std::wstring user; bool local = true;
        if (!FindUser(sid, user, local)) {
            if (fallbackUser.empty()) { Send(L"NOUSER"); return; }
            user = fallbackUser;
            local = _wcsnicmp(user.c_str(), L"MicrosoftAccount\\", 17) != 0;
        }
        if (pack == L"local" || pack == L"connected") {
            local = pack == L"local";
            if (!fallbackUser.empty()) user = fallbackUser;
        }
        Send(std::wstring(L"OFFERED") + L'\0' + (local ? L"local" : L"connected"));
        auto c = new (std::nothrow) Credential(this, _scenario, sid, user, local);
        if (!c) return;
        c->SetPassword(password);
        AcquireSRWLockExclusive(&_lock);
        Credential* old = _credential; _credential = c;
        ReleaseSRWLockExclusive(&_lock);
        if (old) { old->Forget(); old->Release(); }
        Changed();
    }
    bool Pending() { AcquireSRWLockShared(&_lock); bool p = _credential && _credential->Usable(); ReleaseSRWLockShared(&_lock); return p; }
    void Expire() { if (Pending()) { Drop(); Send(L"EXPIRED"); Changed(); } }
    void Drop() {
        AcquireSRWLockExclusive(&_lock);
        Credential* old = _credential; _credential = nullptr;
        ReleaseSRWLockExclusive(&_lock);
        if (old) { old->Forget(); old->Release(); }
    }
    void Send(const std::wstring& m) { _link.Send(m); }
    void Changed() {
        AcquireSRWLockShared(&_lock);
        ICredentialProviderEvents* e = _events; UINT_PTR c = _context;
        if (e) e->AddRef();
        ReleaseSRWLockShared(&_lock);
        if (e) { e->CredentialsChanged(c); e->Release(); }
    }
private:
    ~Provider() { Drop(); if (_users) _users->Release(); InterlockedDecrement(&g_refs); }
    bool FindUser(const std::wstring& sid, std::wstring& user, bool& local) {
        AcquireSRWLockShared(&_lock);
        ICredentialProviderUserArray* users = _users;
        if (users) users->AddRef();
        ReleaseSRWLockShared(&_lock);
        if (!users) return false;
        bool found = false; DWORD n = 0; users->GetCount(&n);
        for (DWORD i = 0; i < n && !found; i++) {
            ICredentialProviderUser* u = nullptr;
            if (FAILED(users->GetAt(i, &u))) continue;
            PWSTR s = nullptr, name = nullptr; GUID kind{};
            if (SUCCEEDED(u->GetSid(&s)) && s && sid == s && SUCCEEDED(u->GetStringValue(PKEY_Identity_QualifiedUserName, &name)) && name) {
                user = name; found = true;
                local = FAILED(u->GetProviderID(&kind)) || kind == Identity_LocalUserProvider;
            }
            CoTaskMemFree(s); CoTaskMemFree(name); u->Release();
        }
        users->Release();
        return found;
    }
    LONG _ref = 1;
    CREDENTIAL_PROVIDER_USAGE_SCENARIO _scenario = CPUS_INVALID;
    SRWLOCK _lock = SRWLOCK_INIT;
    ICredentialProviderEvents* _events = nullptr;
    UINT_PTR _context = 0;
    ICredentialProviderUserArray* _users = nullptr;
    Credential* _credential = nullptr;
    Link _link;
};

// ---------------------------------------------------------------------------------------------------------------------
Credential::Credential(Provider* owner, CREDENTIAL_PROVIDER_USAGE_SCENARIO scenario, std::wstring sid, std::wstring user, bool local)
    : _owner(owner), _scenario(scenario), _sid(std::move(sid)), _user(std::move(user)), _local(local) { _owner->AddRef(); InterlockedIncrement(&g_refs); }
Credential::~Credential() { _owner->Release(); InterlockedDecrement(&g_refs); }

static HRESULT NegotiatePackage(ULONG* package) {
    HANDLE lsa;
    NTSTATUS s = LsaConnectUntrusted(&lsa);
    if (s < 0) return HRESULT_FROM_NT(s);
    char name[] = NEGOSSP_NAME_A;
    LSA_STRING n{static_cast<USHORT>(strlen(name)), static_cast<USHORT>(sizeof(name)), name};
    s = LsaLookupAuthenticationPackage(lsa, &n, package);
    LsaDeregisterLogonProcess(lsa);
    return s < 0 ? HRESULT_FROM_NT(s) : S_OK;
}

HRESULT Credential::PackLocal(CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION* out) {
    size_t slash = _user.find(L'\\');
    std::wstring domain = slash == std::wstring::npos ? L"." : _user.substr(0, slash);
    std::wstring name = slash == std::wstring::npos ? _user : _user.substr(slash + 1);
    USHORT cd = static_cast<USHORT>(domain.size() * 2), cn = static_cast<USHORT>(name.size() * 2), cp = static_cast<USHORT>(wcslen(_password.Data()) * 2);
    DWORD size = sizeof(KERB_INTERACTIVE_UNLOCK_LOGON) + cd + cn + cp;
    auto k = static_cast<KERB_INTERACTIVE_UNLOCK_LOGON*>(CoTaskMemAlloc(size));
    if (!k) return E_OUTOFMEMORY;
    ZeroMemory(k, size);
    k->Logon.MessageType = _scenario == CPUS_UNLOCK_WORKSTATION ? KerbWorkstationUnlockLogon : KerbInteractiveLogon;
    BYTE* base = reinterpret_cast<BYTE*>(k); DWORD at = sizeof(*k);
    auto put = [&](UNICODE_STRING& u, const wchar_t* text, USHORT bytes) {
        u.Length = u.MaximumLength = bytes; u.Buffer = reinterpret_cast<PWSTR>(static_cast<ULONG_PTR>(at));
        CopyMemory(base + at, text, bytes); at += bytes;
    };
    put(k->Logon.LogonDomainName, domain.c_str(), cd);
    put(k->Logon.UserName, name.c_str(), cn);
    put(k->Logon.Password, _password.Data(), cp);
    out->rgbSerialization = base; out->cbSerialization = size;
    return S_OK;
}

HRESULT Credential::PackConnected(CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION* out) {
    // A Microsoft account goes through its identity provider, with the password protected for this sign-in session.
    DWORD n = 0; CRED_PROTECTION_TYPE kind;
    CredProtectW(FALSE, _password.Data(), static_cast<DWORD>(wcslen(_password.Data()) + 1), nullptr, &n, &kind);
    if (GetLastError() != ERROR_INSUFFICIENT_BUFFER || !n) return HRESULT_FROM_WIN32(GetLastError());
    std::vector<wchar_t> guarded(n);
    if (!CredProtectW(FALSE, _password.Data(), static_cast<DWORD>(wcslen(_password.Data()) + 1), guarded.data(), &n, &kind))
        return HRESULT_FROM_WIN32(GetLastError());
    const DWORD flags = CRED_PACK_PROTECTED_CREDENTIALS | CRED_PACK_ID_PROVIDER_CREDENTIALS;
    DWORD size = 0;
    if (!CredPackAuthenticationBufferW(flags, const_cast<PWSTR>(_user.c_str()), guarded.data(), nullptr, &size) && GetLastError() != ERROR_INSUFFICIENT_BUFFER)
        return HRESULT_FROM_WIN32(GetLastError());
    auto b = static_cast<BYTE*>(CoTaskMemAlloc(size));
    if (!b) return E_OUTOFMEMORY;
    if (!CredPackAuthenticationBufferW(flags, const_cast<PWSTR>(_user.c_str()), guarded.data(), b, &size)) {
        HRESULT hr = HRESULT_FROM_WIN32(GetLastError()); CoTaskMemFree(b); return hr;
    }
    out->rgbSerialization = b; out->cbSerialization = size;
    return S_OK;
}

IFACEMETHODIMP Credential::GetSerialization(CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE* response, CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION* out,
                                            PWSTR* text, CREDENTIAL_PROVIDER_STATUS_ICON* icon) {
    *response = CPGSR_NO_CREDENTIAL_NOT_FINISHED; *text = nullptr; *icon = CPSI_NONE; ZeroMemory(out, sizeof(*out));
    AcquireSRWLockExclusive(&_lock);
    HRESULT hr = _password.Empty() ? E_FAIL : NegotiatePackage(&out->ulAuthenticationPackage);
    if (SUCCEEDED(hr)) hr = _local ? PackLocal(out) : PackConnected(out);
    _password.Clear(); // one attempt per message from the service, whatever happens next
    ReleaseSRWLockExclusive(&_lock);
    if (FAILED(hr)) { _owner->Send(L"FAILED" + std::wstring(1, L'\0') + std::to_wstring(static_cast<unsigned>(hr))); return hr; }
    out->clsidCredentialProvider = CLSID_PairlyUnlock;
    *response = CPGSR_RETURN_CREDENTIAL_FINISHED;
    _owner->Send(L"SUBMITTED");
    return S_OK;
}

IFACEMETHODIMP Credential::ReportResult(NTSTATUS status, NTSTATUS sub, PWSTR* text, CREDENTIAL_PROVIDER_STATUS_ICON* icon) {
    *text = nullptr; *icon = CPSI_NONE;
    std::wstring m = L"RESULT"; m += L'\0'; m += std::to_wstring(static_cast<unsigned>(status)); m += L'\0'; m += std::to_wstring(static_cast<unsigned>(sub));
    _owner->Send(m);
    // Windows shows its own message after a failure and waits for OK, so the service checks the password with Windows
    // before it hands one over. A failure here is then rare: an expired or disabled account, for example.
    return S_OK;
}

// ---------------------------------------------------------------------------------------------------------------------
HRESULT Link::Start(CREDENTIAL_PROVIDER_USAGE_SCENARIO scenario) {
    if (_thread) return S_OK;
    _scenario = scenario;
    _stop = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    _wake = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    if (_stop && _wake) _thread = CreateThread(nullptr, 0, Run, this, 0, nullptr);
    return S_OK; // the other ways to sign in must work even if this one cannot
}

void Link::Stop() {
    if (_stop) SetEvent(_stop);
    if (_thread) { WaitForSingleObject(_thread, 5000); CloseHandle(_thread); _thread = nullptr; }
    if (_stop) { CloseHandle(_stop); _stop = nullptr; }
    if (_wake) { CloseHandle(_wake); _wake = nullptr; }
}

void Link::Send(const std::wstring& message) {
    AcquireSRWLockExclusive(&_lock);
    _out.push_back(message);
    ReleaseSRWLockExclusive(&_lock);
    if (_wake) SetEvent(_wake);
}

bool Link::ServerIsSystem(HANDLE pipe) {
    ULONG pid = 0; bool ok = false;
    if (!GetNamedPipeServerProcessId(pipe, &pid)) return false;
    HANDLE process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid), token = nullptr;
    if (!process) return false;
    if (OpenProcessToken(process, TOKEN_QUERY, &token)) {
        BYTE buffer[sizeof(TOKEN_USER) + SECURITY_MAX_SID_SIZE]; DWORD n = 0;
        ok = GetTokenInformation(token, TokenUser, buffer, sizeof(buffer), &n) && IsWellKnownSid(reinterpret_cast<TOKEN_USER*>(buffer)->User.Sid, WinLocalSystemSid);
        CloseHandle(token);
    }
    CloseHandle(process);
    return ok;
}

void Link::Loop() {
    while (WaitForSingleObject(_stop, 0) != WAIT_OBJECT_0) {
        HANDLE pipe = CreateFileW(PipeName, GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING,
                                  FILE_FLAG_OVERLAPPED | SECURITY_SQOS_PRESENT | SECURITY_IDENTIFICATION, nullptr);
        if (pipe != INVALID_HANDLE_VALUE) {
            if (ServerIsSystem(pipe)) Serve(pipe);
            CloseHandle(pipe);
        }
        _owner->Expire();
        if (WaitForSingleObject(_stop, 500) == WAIT_OBJECT_0) break;
    }
}

void Link::Serve(HANDLE pipe) {
    DWORD mode = PIPE_READMODE_MESSAGE;
    if (!SetNamedPipeHandleState(pipe, &mode, nullptr, nullptr)) return;
    DWORD session = 0; ProcessIdToSessionId(GetCurrentProcessId(), &session);
    AcquireSRWLockExclusive(&_lock); _out.clear(); ReleaseSRWLockExclusive(&_lock);
    std::wstring hello = L"READY"; hello += L'\0'; hello += _scenario == CPUS_UNLOCK_WORKSTATION ? L"unlock" : L"logon"; hello += L'\0'; hello += std::to_wstring(session);
    Send(hello);

    HANDLE done = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    if (!done) return;
    wchar_t in[1024]; OVERLAPPED read{}; read.hEvent = done;
    ULONGLONG expires = 0; bool open = true, reading = false;
    while (open) {
        if (!reading) {
            ResetEvent(done);
            if (!ReadFile(pipe, in, sizeof(in) - 2 * sizeof(wchar_t), nullptr, &read) && GetLastError() != ERROR_IO_PENDING) break;
            reading = true;
        }
        DWORD wait = INFINITE;
        if (expires) { ULONGLONG now = GetTickCount64(); wait = now >= expires ? 0 : static_cast<DWORD>(expires - now); }
        HANDLE all[] = {_stop, done, _wake};
        DWORD r = WaitForMultipleObjects(3, all, FALSE, wait);
        if (r == WAIT_TIMEOUT) { expires = 0; _owner->Expire(); }
        else if (r == WAIT_OBJECT_0) open = false;
        else if (r == WAIT_OBJECT_0 + 1) {
            DWORD got = 0; reading = false;
            if (!GetOverlappedResult(pipe, &read, &got, FALSE)) { open = false; }
            else {
                in[got / 2] = in[got / 2 + 1] = 0;
                std::vector<const wchar_t*> f; const wchar_t* end = in + got / 2;
                for (const wchar_t* p = in; p < end && f.size() < 5; p += wcslen(p) + 1) f.push_back(p);
                if (f.size() >= 4 && !wcscmp(f[0], L"UNLOCK")) { _owner->Offer(f[1], f[2], f[3], f.size() > 4 ? f[4] : L""); expires = GetTickCount64() + CredentialLifetimeMs; }
            }
            SecureZeroMemory(in, sizeof(in));
        }
        // Anything to say goes out before the pipe closes, so a result is not lost when the screen goes away.
        std::vector<std::wstring> out;
        AcquireSRWLockExclusive(&_lock); out.swap(_out); ReleaseSRWLockExclusive(&_lock);
        for (auto& m : out) {
            OVERLAPPED w{}; w.hEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr); DWORD n;
            if (!w.hEvent) break;
            if (WriteFile(pipe, m.data(), static_cast<DWORD>(m.size() * 2), nullptr, &w) || GetLastError() == ERROR_IO_PENDING) {
                if (WaitForSingleObject(w.hEvent, 1000) != WAIT_OBJECT_0) CancelIoEx(pipe, &w);
                GetOverlappedResult(pipe, &w, &n, TRUE);
            }
            CloseHandle(w.hEvent);
        }
        // A refused sign-in takes the tile away again, so the user is left with the usual ways to sign in.
        for (auto& m : out)
            if (m.rfind(L"FAILED", 0) == 0 || (m.rfind(L"RESULT", 0) == 0 && m.compare(7, 2, std::wstring(L"0") + L'\0') != 0)) { _owner->Drop(); _owner->Changed(); }
    }
    if (reading) { DWORD n; CancelIoEx(pipe, &read); GetOverlappedResult(pipe, &read, &n, TRUE); }
    SecureZeroMemory(in, sizeof(in));
    CloseHandle(done);
}

// ---------------------------------------------------------------------------------------------------------------------
class Factory : public IClassFactory {
public:
    IFACEMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        static const QITAB qit[] = {QITABENT(Factory, IClassFactory), {0}};
        return QISearch(this, qit, riid, ppv);
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return 2; }
    IFACEMETHODIMP_(ULONG) Release() override { return 1; }
    IFACEMETHODIMP CreateInstance(IUnknown* outer, REFIID riid, void** ppv) override {
        *ppv = nullptr;
        if (outer) return CLASS_E_NOAGGREGATION;
        auto p = new (std::nothrow) Provider();
        if (!p) return E_OUTOFMEMORY;
        HRESULT hr = p->QueryInterface(riid, ppv);
        p->Release();
        return hr;
    }
    IFACEMETHODIMP LockServer(BOOL lock) override { lock ? InterlockedIncrement(&g_refs) : InterlockedDecrement(&g_refs); return S_OK; }
};

STDAPI DllCanUnloadNow() { return g_refs > 0 ? S_FALSE : S_OK; }
STDAPI DllGetClassObject(REFCLSID clsid, REFIID riid, void** ppv) {
    static Factory factory;
    *ppv = nullptr;
    return clsid == CLSID_PairlyUnlock ? factory.QueryInterface(riid, ppv) : CLASS_E_CLASSNOTAVAILABLE;
}
BOOL WINAPI DllMain(HINSTANCE module, DWORD reason, void*) { if (reason == DLL_PROCESS_ATTACH) DisableThreadLibraryCalls(module); return TRUE; }