namespace Pairly.Continuity.Protocol;

public static class MessageTypes
{
    public const string HostEndpoints = "host.endpoints";
    public const string DeviceInfo = "device.info";

    // Files sent between devices.
    public const string FileOffer = "file.offer";
    public const string FileResult = "file.result";

    // The PC's shared folders, browsed from a phone.
    public const string FolderList = "folder.list";
    public const string FolderListing = "folder.listing";
    public const string FileFetch = "file.fetch";

    // A phone as the PC's remote.
    public const string PcControl = "pc.control";
    public const string PcState = "pc.state";

    public const string Peers = "peers";
    public const string Error = "error";

    // Handoff.
    public const string ActivityList = "activity.list";
    public const string HandoffPull = "handoff.pull";
    public const string HandoffDeliver = "handoff.deliver";
    public const string HandoffResult = "handoff.result";

    // Streams and remote control.
    public const string MediaChannel = "media.channel";
    public const string StreamControl = "stream.control";
    public const string MediaCommand = "media.command";

    // Choosing the app a handoff continues in.
    public const string HandoffOptions = "handoff.options";
    public const string AppCatalog = "apps.catalog";
    public const string AppPreferences = "apps.preferences";
    public const string AppPreferenceRemove = "apps.preference.remove";

    /// <summary>The PC sends every device the recent handoffs; a device asks it to clear them.</summary>
    public const string Timeline = "timeline";
    public const string TimelineClear = "timeline.clear";

    /// <summary>The PC noticed a phone come near it or go away, from the phone's Bluetooth signal.</summary>
    public const string Proximity = "proximity";

    /// <summary>A phone started walking (its step sensor), for the PC to tell leaving from sitting.</summary>
    public const string DeviceMotion = "device.motion";

    /// <summary>A device started or stopped sending what it plays, for the PC's speakers.</summary>
    public const string DeviceSound = "device.sound";

    /// <summary>The PC asks the phone to show its hotspot switch, to join the hotspot after.</summary>
    public const string HotspotOpen = "hotspot.open";
}
