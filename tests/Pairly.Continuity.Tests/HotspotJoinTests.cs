using Pairly.Continuity.Net;

namespace Pairly.Continuity.Tests;

public class HotspotJoinTests
{
    [Fact]
    public void ReadsSavedNetworksInAnyLanguage()
    {
        const string german = "\r\nProfile auf Schnittstelle WLAN:\r\n\r\nGruppenrichtlinienprofile (schreibgeschützt)\r\n---------------------------------\r\n    <Kein>\r\n\r\n" +
            "Benutzerprofile\r\n---------------\r\n    Profil für alle Benutzer : Tobias's S25\r\n    Profil für alle Benutzer : Pokémon Go\r\n";
        Assert.Equal(["Tobias's S25", "Pokémon Go"], HotspotJoin.ProfileNames(german));

        const string english = "Profiles on interface Wi-Fi:\n\nUser profiles\n-------------\n    All User Profile     : Home : 5G\n";
        Assert.Equal(["5G"], HotspotJoin.ProfileNames(english));
    }
}
