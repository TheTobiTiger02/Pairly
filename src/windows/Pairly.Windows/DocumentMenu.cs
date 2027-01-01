using Microsoft.Win32;

namespace Pairly.Windows;

/// <summary>
/// "Send to phone or tablet" for PDFs in the Explorer's right-click menu (on Windows 11 under Show
/// more options). Only for the installed version: a development build would leave a dead entry, and
/// the Store package may not write there.
/// </summary>
internal static class DocumentMenu
{
    public const string Argument = "--send-document";
    private const string KeyPath = @"Software\Classes\SystemFileAssociations\.pdf\shell\Pairly.Send";

    public static void Set(bool on, string label)
    {
        try
        {
            if (!on || Environment.ProcessPath is not { } program) { Remove(); return; }
            using var key = Registry.CurrentUser.CreateSubKey(KeyPath);
            key.SetValue("MUIVerb", label);
            key.SetValue("Icon", $"\"{program}\",0");
            key.SetValue("MultiSelectModel", "Single");
            using var command = key.CreateSubKey("command");
            command.SetValue("", $"\"{program}\" {Argument} \"%1\"");
        }
        catch (Exception ex) when (ex is UnauthorizedAccessException or System.IO.IOException or System.Security.SecurityException) { System.Diagnostics.Debug.WriteLine(ex); }
    }

    public static void Remove()
    {
        try { Registry.CurrentUser.DeleteSubKeyTree(KeyPath, throwOnMissingSubKey: false); }
        catch (Exception ex) when (ex is UnauthorizedAccessException or System.IO.IOException or System.Security.SecurityException) { System.Diagnostics.Debug.WriteLine(ex); }
    }
}
