using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Pairly.Windows.Localization;
using KeyEventArgs = System.Windows.Input.KeyEventArgs;

namespace Pairly.Windows;

/// <summary>The search in the title bar, over what this PC already has: conversations, the open folder and apps.</summary>
public partial class MainWindow
{
    private void GlobalSearch_TextChanged(object sender, TextChangedEventArgs e) => FilterSoon("global", RunGlobalSearch);

    private void GlobalSearch_Focused(object sender, KeyboardFocusChangedEventArgs e)
    {
        if (GlobalSearchBox.Text.Trim().Length > 0) RunGlobalSearch();
    }

    private void RunGlobalSearch()
    {
        var query = GlobalSearchBox.Text.Trim();
        if (query.Length == 0)
        {
            GlobalSearchPopup.IsOpen = false;
            return;
        }

        bool Has(string? text) => text?.Contains(query, StringComparison.CurrentCultureIgnoreCase) == true;
        var results = _smsThreads.Where(thread => Has(thread.DisplayName) || Has(thread.Snippet))
            .OrderByDescending(thread => thread.UpdatedAt).Take(5)
            .Select(thread => new SearchResult("\xE8BD", thread.DisplayName, thread.Snippet, L.T("search_kind_message"), () =>
            {
                SelectPage(0);
                SmsThreadsList.SelectedItem = thread;
            }))
            .Concat(_allStorageItems.Where(item => Has(item.Name)).Take(5)
                .Select(item => new SearchResult(item.IsFile ? "\xE8A5" : "\xE8B7", item.Name, item.Details, L.T("search_kind_file"), () =>
                {
                    SelectPage(FilesTabIndex);
                    StorageItemsList.SelectedItem = item;
                })))
            .Concat(_apps.Where(app => Has(app.Label)).Take(5)
                .Select(app => new SearchResult("\xE71D", app.Label, string.Empty, L.T("search_kind_app"), () => SelectPage(AppsTabIndex))))
            .ToArray();
        GlobalSearchResults.ItemsSource = results;
        GlobalSearchEmpty.Visibility = results.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        GlobalSearchPopup.IsOpen = true;
    }

    private void GlobalSearch_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Escape)
        {
            GlobalSearchBox.Clear();
            GlobalSearchPopup.IsOpen = false;
        }
        else if (e.Key == Key.Enter)
        {
            OpenSearchResult(GlobalSearchResults.Items.Count > 0 ? GlobalSearchResults.Items[0] : null);
        }
        else if (e.Key == Key.Down && GlobalSearchResults.Items.Count > 0)
        {
            GlobalSearchResults.SelectedIndex = 0;
            (GlobalSearchResults.ItemContainerGenerator.ContainerFromIndex(0) as ListBoxItem)?.Focus();
        }
        else
        {
            return;
        }

        e.Handled = true;
    }

    private void GlobalSearchResults_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key != Key.Enter) return;
        OpenSearchResult(GlobalSearchResults.SelectedItem);
        e.Handled = true;
    }

    private void GlobalSearchResult_Clicked(object sender, MouseButtonEventArgs e) =>
        OpenSearchResult((e.OriginalSource as FrameworkElement)?.DataContext);

    private void OpenSearchResult(object? item)
    {
        if (item is not SearchResult result) return;
        GlobalSearchPopup.IsOpen = false;
        GlobalSearchBox.Clear();
        result.Open();
    }

    private void CopyCode_Click(object sender, RoutedEventArgs e)
    {
        e.Handled = true;
        if (sender is FrameworkElement { Tag: string { Length: > 0 } code } && OneTimeCode.Copy(code)) ShowToast(L.T("code_copied"));
    }
}

public sealed record SearchResult(string Glyph, string Title, string Detail, string Kind, Action Open)
{
    public bool HasDetail => Detail.Length > 0;
    public override string ToString() => Title + ", " + Kind;
}

/// <summary>The one-time code in a message, if it plainly has exactly one.</summary>
public static class OneTimeCode
{
    public static string Find(string text)
    {
        if (!Regex.IsMatch(text, @"(?i)\b(code|otp|pin|tan|einmalcode|bestätigungscode|verification)\b")) return string.Empty;
        var digits = Regex.Matches(text, @"(?<!\d)\d{4,8}(?!\d)");
        return digits.Count == 1 ? digits[0].Value : string.Empty;
    }

    /// <summary>Copies the code for this PC only: not to the phone, and not to the clipboard history.</summary>
    public static bool Copy(string code)
    {
        try
        {
            var data = new System.Windows.DataObject();
            data.SetText(code);
            data.SetData("Pairly.LocalOnly", "1");
            data.SetData("ExcludeClipboardContentFromMonitorProcessing", new System.IO.MemoryStream(new byte[4]));
            System.Windows.Clipboard.SetDataObject(data, true);
            return true;
        }
        catch (System.Runtime.InteropServices.ExternalException)
        {
            return false;
        }
    }
}
