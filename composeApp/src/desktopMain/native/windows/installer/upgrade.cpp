// Erases the install folder records that make older versions delete that whole folder when they are
// removed. Called by the MSI before it removes them; see prepare-msi.ps1.

#include <windows.h>
#include <msiquery.h>

#include <string>
#include <vector>

namespace {

LSTATUS forgetFolder(HKEY product, const wchar_t* version, const wchar_t* valueName) {
    HKEY key;
    auto result = RegOpenKeyExW(product, version, 0, KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_64KEY, &key);
    if (result != ERROR_SUCCESS) return result;

    result = RegDeleteValueW(key, valueName);
    if (result == ERROR_FILE_NOT_FOUND) result = ERROR_SUCCESS;
    RegCloseKey(key);
    return result;
}

LSTATUS forgetAllFolders(const std::wstring& productKey, const std::wstring& valueName) {
    HKEY product;
    auto result = RegOpenKeyExW(HKEY_LOCAL_MACHINE, productKey.c_str(), 0,
                                KEY_ENUMERATE_SUB_KEYS | KEY_WOW64_64KEY, &product);
    if (result == ERROR_FILE_NOT_FOUND) return ERROR_SUCCESS;  // Nothing installed before.
    if (result != ERROR_SUCCESS) return result;

    for (DWORD index = 0;; ++index) {
        wchar_t version[256];
        DWORD size = ARRAYSIZE(version);
        result = RegEnumKeyExW(product, index, version, &size, nullptr, nullptr, nullptr, nullptr);
        if (result == ERROR_NO_MORE_ITEMS) {
            result = ERROR_SUCCESS;
            break;
        }
        if (result != ERROR_SUCCESS) break;
        result = forgetFolder(product, version, valueName.c_str());
        if (result != ERROR_SUCCESS) break;
    }
    RegCloseKey(product);
    return result;
}

// "Software\Vendor\App|value name", set by prepare-msi.ps1.
LSTATUS run(MSIHANDLE install) {
    DWORD size = 0;
    wchar_t empty[] = L"";
    if (MsiGetPropertyW(install, L"CustomActionData", empty, &size) != ERROR_MORE_DATA) return ERROR_INVALID_DATA;
    std::vector<wchar_t> buffer(++size);
    if (MsiGetPropertyW(install, L"CustomActionData", buffer.data(), &size) != ERROR_SUCCESS) return ERROR_INVALID_DATA;

    const std::wstring data(buffer.data(), size);
    const auto separator = data.find(L'|');
    if (separator == std::wstring::npos || separator == 0 || separator + 1 == data.size()) return ERROR_INVALID_DATA;
    return forgetAllFolders(data.substr(0, separator), data.substr(separator + 1));
}

}  // namespace

extern "C" __declspec(dllexport) UINT __stdcall ForgetInstallFolders(MSIHANDLE install) {
    const auto result = run(install);
    if (result == ERROR_SUCCESS) return ERROR_SUCCESS;

    // Going on would let the old version delete everything in its folder, so stop: Windows Installer
    // rolls back and the old version stays as it was.
    PMSIHANDLE message = MsiCreateRecord(1);
    MsiRecordSetStringW(message, 0,
                        L"Setup stopped to protect your files. The installed version could not be updated "
                        L"safely (Windows error [1]). Please do not uninstall it before asking for help.");
    MsiRecordSetInteger(message, 1, static_cast<int>(result));
    MsiProcessMessage(install, INSTALLMESSAGE_ERROR, message);
    return ERROR_INSTALL_FAILURE;
}
