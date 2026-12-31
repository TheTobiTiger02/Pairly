using Pairly.Windows.Controls;

namespace Pairly.Windows;

/// <summary>What is new since the user last looked, as counts in the navigation.</summary>
public partial class MainWindow
{
    private const int MaxReadThreads = 500;

    private void MarkThreadRead(SmsThreadViewModel thread)
    {
        if (thread.ReadUntil >= thread.UpdatedAt) return;
        thread.MarkRead(thread.UpdatedAt);
        _preferences.ReadThreads[thread.ThreadKey] = thread.UpdatedAt;
        foreach (var old in _preferences.ReadThreads.OrderByDescending(entry => entry.Value).Skip(MaxReadThreads).ToArray())
        {
            _preferences.ReadThreads.Remove(old.Key);
        }

        _preferences.Save();
        UpdateBadges();
    }

    private void UpdateBadges()
    {
        if (NavMessages is null || MainTabs is null) return;
        if (MainTabs.SelectedIndex == NotificationsTabIndex && IsActive && _notifications.Count > 0)
        {
            var newest = _notifications.Max(notification => notification.PostedAt);
            if (newest > _preferences.NotificationsSeenAt)
            {
                _preferences.NotificationsSeenAt = newest;
                _preferences.Save();
            }
        }

        Fluent.SetBadge(NavMessages, Count(_smsThreads.Count(thread => thread.HasUnread)));
        Fluent.SetBadge(NavNotifications, Count(_notifications.Count(notification => notification.Clearable
            && notification.PostedAt > _preferences.NotificationsSeenAt
            && !_mutedNotificationPackages.Contains(notification.PackageName))));
    }

    private static string Count(int count) => count switch { 0 => string.Empty, > 99 => "99+", _ => count.ToString() };
}
