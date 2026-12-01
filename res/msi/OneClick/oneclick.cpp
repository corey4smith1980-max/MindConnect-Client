// Double-click launcher for the unattended host MSI.
//
// Layout of this executable, produced by pack_oneclick.py:
//   [this stub][MSI bytes][uint64 little-endian MSI length]
// The stub asks Windows for elevation via its manifest, then installs that MSI
// with no interface. The user never passes /qn and never opens a shell.

#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <msi.h>
#include <strsafe.h>

#include <stddef.h>

#pragma comment(lib, "msi.lib")

static const unsigned char kMsiMagic[8] = {
    0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1};

static const wchar_t* kInstallProperties =
    L"ALLUSERS=1 STARTUPSHORTCUTS=0 REBOOT=ReallySuppress MSIRESTARTMANAGERCONTROL=Disable";

static void fail(const wchar_t* text) {
    MessageBoxW(NULL, text, L"MindConnect", MB_OK | MB_ICONERROR);
}

static bool read_exact(HANDLE file, void* data, DWORD size) {
    unsigned char* out = static_cast<unsigned char*>(data);
    DWORD pending = size;
    while (pending > 0) {
        DWORD got = 0;
        if (!ReadFile(file, out, pending, &got, NULL) || got == 0) {
            return false;
        }
        out += got;
        pending -= got;
    }
    return true;
}

static bool write_exact(HANDLE file, const void* data, DWORD size) {
    const unsigned char* in = static_cast<const unsigned char*>(data);
    DWORD pending = size;
    while (pending > 0) {
        DWORD wrote = 0;
        if (!WriteFile(file, in, pending, &wrote, NULL) || wrote == 0) {
            return false;
        }
        in += wrote;
        pending -= wrote;
    }
    return true;
}

// Returns the MSI length stored in the last 8 bytes, or 0 when this is not a packed installer.
static unsigned long long payload_length(HANDLE self, unsigned long long file_size) {
    if (file_size < sizeof(kMsiMagic) + sizeof(unsigned long long)) {
        return 0;
    }
    LARGE_INTEGER pos;
    pos.QuadPart = static_cast<LONGLONG>(file_size - sizeof(unsigned long long));
    if (!SetFilePointerEx(self, pos, NULL, FILE_BEGIN)) {
        return 0;
    }
    unsigned long long length = 0;
    if (!read_exact(self, &length, sizeof(length))) {
        return 0;
    }
    if (length < sizeof(kMsiMagic) || length > file_size - sizeof(unsigned long long)) {
        return 0;
    }
    pos.QuadPart = static_cast<LONGLONG>(file_size - sizeof(unsigned long long) - length);
    if (!SetFilePointerEx(self, pos, NULL, FILE_BEGIN)) {
        return 0;
    }
    unsigned char magic[sizeof(kMsiMagic)] = {};
    if (!read_exact(self, magic, sizeof(magic))) {
        return 0;
    }
    for (size_t i = 0; i < sizeof(kMsiMagic); ++i) {
        if (magic[i] != kMsiMagic[i]) {
            return 0;
        }
    }
    // Leave the file pointer at the first MSI byte.
    if (!SetFilePointerEx(self, pos, NULL, FILE_BEGIN)) {
        return 0;
    }
    return length;
}

static bool extract_msi(const wchar_t* self_path, wchar_t* msi_path, DWORD msi_path_chars) {
    HANDLE self = CreateFileW(
        self_path,
        GENERIC_READ,
        FILE_SHARE_READ,
        NULL,
        OPEN_EXISTING,
        FILE_ATTRIBUTE_NORMAL,
        NULL);
    if (self == INVALID_HANDLE_VALUE) {
        fail(L"MindConnect setup could not read its own file.");
        return false;
    }
    LARGE_INTEGER size;
    if (!GetFileSizeEx(self, &size) || size.QuadPart <= 0) {
        CloseHandle(self);
        fail(L"MindConnect setup could not read its own file.");
        return false;
    }
    unsigned long long length = payload_length(self, static_cast<unsigned long long>(size.QuadPart));
    if (length == 0) {
        CloseHandle(self);
        fail(L"This MindConnect setup file is incomplete. Download it again.");
        return false;
    }

    wchar_t temp_dir[MAX_PATH];
    DWORD temp_len = GetTempPathW(MAX_PATH, temp_dir);
    if (temp_len == 0 || temp_len >= MAX_PATH) {
        CloseHandle(self);
        fail(L"MindConnect setup could not find a temporary folder.");
        return false;
    }
    if (FAILED(StringCchPrintfW(msi_path, msi_path_chars, L"%sMindConnect-%lu.msi", temp_dir, GetCurrentProcessId()))) {
        CloseHandle(self);
        fail(L"MindConnect setup could not name its temporary file.");
        return false;
    }

    HANDLE out = CreateFileW(
        msi_path,
        GENERIC_WRITE,
        0,
        NULL,
        CREATE_ALWAYS,
        FILE_ATTRIBUTE_TEMPORARY,
        NULL);
    if (out == INVALID_HANDLE_VALUE) {
        CloseHandle(self);
        fail(L"MindConnect setup could not create a temporary file.");
        return false;
    }

    const DWORD buf_size = 1024 * 1024;
    unsigned char* buffer = static_cast<unsigned char*>(HeapAlloc(GetProcessHeap(), 0, buf_size));
    if (buffer == NULL) {
        CloseHandle(out);
        CloseHandle(self);
        DeleteFileW(msi_path);
        fail(L"MindConnect setup ran out of memory.");
        return false;
    }

    unsigned long long remaining = length;
    bool copied = true;
    while (remaining > 0) {
        DWORD chunk = remaining > buf_size ? buf_size : static_cast<DWORD>(remaining);
        if (!read_exact(self, buffer, chunk) || !write_exact(out, buffer, chunk)) {
            copied = false;
            break;
        }
        remaining -= chunk;
    }
    HeapFree(GetProcessHeap(), 0, buffer);
    CloseHandle(out);
    CloseHandle(self);
    if (!copied) {
        DeleteFileW(msi_path);
        fail(L"MindConnect setup could not unpack the installer.");
        return false;
    }
    return true;
}

static void install_log_path(wchar_t* path, DWORD path_chars) {
    wchar_t program_data[MAX_PATH];
    DWORD n = GetEnvironmentVariableW(L"ProgramData", program_data, MAX_PATH);
    if (n == 0 || n >= MAX_PATH) {
        lstrcpynW(program_data, L"C:\\ProgramData", MAX_PATH);
    }
    if (FAILED(StringCchPrintfW(path, path_chars, L"%s\\BetterDesk", program_data))) {
        lstrcpynW(path, L"C:\\ProgramData\\BetterDesk", path_chars);
    }
    CreateDirectoryW(path, NULL);
    if (FAILED(StringCchPrintfW(path, path_chars, L"%s\\BetterDesk\\oneclick-install.log", program_data))) {
        lstrcpynW(path, L"C:\\ProgramData\\BetterDesk\\oneclick-install.log", path_chars);
    }
}

static bool install_succeeded(UINT code) {
    return code == ERROR_SUCCESS || code == ERROR_SUCCESS_REBOOT_REQUIRED;
}

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR, int) {
    HANDLE mutex = CreateMutexW(NULL, FALSE, L"Local\\MindConnectOneClickSetup");
    if (mutex != NULL && GetLastError() == ERROR_ALREADY_EXISTS) {
        CloseHandle(mutex);
        fail(L"MindConnect setup is already running.");
        return 1;
    }

    wchar_t self_path[32768];
    DWORD self_len = GetModuleFileNameW(NULL, self_path, 32768);
    if (self_len == 0 || self_len >= 32768) {
        fail(L"MindConnect setup could not find its own file. Move it to a shorter path and try again.");
        if (mutex != NULL) {
            CloseHandle(mutex);
        }
        return 1;
    }

    wchar_t msi_path[MAX_PATH];
    msi_path[0] = L'\0';
    if (!extract_msi(self_path, msi_path, MAX_PATH)) {
        if (mutex != NULL) {
            CloseHandle(mutex);
        }
        return 1;
    }

    wchar_t log_path[MAX_PATH];
    install_log_path(log_path, MAX_PATH);
    MsiEnableLogW(
        INSTALLLOGMODE_FATALEXIT | INSTALLLOGMODE_ERROR | INSTALLLOGMODE_WARNING |
            INSTALLLOGMODE_USER | INSTALLLOGMODE_INFO | INSTALLLOGMODE_ACTIONSTART,
        log_path,
        INSTALLLOGATTRIBUTES_FLUSHEACHLINE);

    MsiSetInternalUI(INSTALLUILEVEL_NONE, NULL);
    UINT result = MsiInstallProductW(msi_path, kInstallProperties);
    DeleteFileW(msi_path);

    if (!install_succeeded(result)) {
        wchar_t message[512];
        if (FAILED(StringCchPrintfW(
                message,
                512,
                L"MindConnect setup failed (%u).\nDetails were saved to:\n%s",
                result,
                log_path))) {
            lstrcpynW(message, L"MindConnect setup failed.", 512);
        }
        fail(message);
        if (mutex != NULL) {
            CloseHandle(mutex);
        }
        return static_cast<int>(result);
    }

    if (mutex != NULL) {
        CloseHandle(mutex);
    }
    return 0;
}
