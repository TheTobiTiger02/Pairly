using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Security.Principal;

namespace Pairly.Remote;

/// <summary>The folder only Windows and administrators can read, and what the service keeps in it.</summary>
internal static class Store
{
    public const int Port = 7820;
    public static readonly string Folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "Pairly Remote");

    /// <summary>
    /// Anyone can create folders in ProgramData, so one that was there before and belongs to somebody else is not trusted:
    /// it goes, with what is in it.
    /// </summary>
    public static void Prepare()
    {
        var system = new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null);
        var administrators = new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null);
        var info = new DirectoryInfo(Folder);
        if (info.Exists)
        {
            var owner = info.GetAccessControl(AccessControlSections.Owner).GetOwner(typeof(SecurityIdentifier));
            if (info.Attributes.HasFlag(FileAttributes.ReparsePoint)) info.Delete();
            else if (!system.Equals(owner) && !administrators.Equals(owner)) info.Delete(true);
        }

        var access = new DirectorySecurity();
        access.SetOwner(administrators);
        access.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        foreach (var sid in new[] { system, administrators })
            access.AddAccessRule(new(sid, FileSystemRights.FullControl, InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit, PropagationFlags.None, AccessControlType.Allow));
        info.Refresh();
        if (!info.Exists) FileSystemAclExtensions.CreateDirectory(access, Folder);
        else info.SetAccessControl(access);
    }

    public static X509Certificate2 Certificate()
    {
        var path = Path.Combine(Folder, "pc.pfx");
        if (!File.Exists(path))
        {
            using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
            var request = new CertificateRequest("CN=Pairly Remote", key, HashAlgorithmName.SHA256);
            var names = new SubjectAlternativeNameBuilder();
            names.AddDnsName("pairly-remote");
            request.CertificateExtensions.Add(names.Build());
            using var made = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-2), DateTimeOffset.UtcNow.AddYears(30));
            File.WriteAllBytes(path + ".tmp", made.Export(X509ContentType.Pfx));
            File.Move(path + ".tmp", path);
        }

        return X509CertificateLoader.LoadPkcs12FromFile(path, null, X509KeyStorageFlags.MachineKeySet);
    }

    public static string Fingerprint(X509Certificate2 certificate) => certificate.GetCertHashString(HashAlgorithmName.SHA256).ToLowerInvariant();

    /// <summary>Where a phone finds this PC: the home network first, then Tailscale.</summary>
    public static string[] Addresses() => Order(NetworkInterface.GetAllNetworkInterfaces()
        .Where(card => card.OperationalStatus == OperationalStatus.Up && card.NetworkInterfaceType != NetworkInterfaceType.Loopback)
        .SelectMany(card => card.GetIPProperties() is var ip ? ip.UnicastAddresses.Select(item => (item.Address, Routed: ip.GatewayAddresses.Any(gate => gate.Address.AddressFamily == AddressFamily.InterNetwork && !gate.Address.Equals(System.Net.IPAddress.Any)))) : []));

    internal static string[] Order(IEnumerable<(System.Net.IPAddress Address, bool Routed)> found) => found
        .Where(item => item.Address.AddressFamily == AddressFamily.InterNetwork && Guard.IsHome(item.Address) && !item.Address.ToString().StartsWith("169.254.", StringComparison.Ordinal))
        .Select(item => (Text: item.Address.ToString(), Rank: item.Routed ? 0 : item.Address.GetAddressBytes()[0] == 100 ? 1 : 2))
        .OrderBy(item => item.Rank).Select(item => item.Text).Distinct().Take(5).ToArray();
}
