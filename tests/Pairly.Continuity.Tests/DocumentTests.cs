using Pairly.Continuity.Apps;
using Pairly.Continuity.Documents;
using Pairly.Continuity.Protocol;

namespace Pairly.Continuity.Tests;

public sealed class DocumentTests : IDisposable
{
    private readonly string _root = Directory.CreateTempSubdirectory("pairly-documents-").FullName;
    private DateTimeOffset _now = new(2027, 1, 1, 12, 0, 0, TimeSpan.Zero);
    private DocumentStore _store;

    public DocumentTests() => _store = Open();

    private DocumentStore Open() => new(Path.Combine(_root, "store"), Path.Combine(_root, "inbox"), () => _now, retry: false);

    public void Dispose()
    {
        _store.Dispose();
        Directory.Delete(_root, recursive: true);
    }

    private string NewFile(string text = "one", string name = "Report.pdf")
    {
        var path = Path.Combine(_root, name);
        File.WriteAllText(path, text);
        return path;
    }

    private string Incoming(string text)
    {
        var path = _store.NewIncoming();
        File.WriteAllText(path, text);
        return path;
    }

    private (UpdateState State, string? Hash) Update(string id, string text, string basedOn, UpdateMode mode = UpdateMode.Ask, string device = "tab") =>
        _store.Update(id, Incoming(text), basedOn, device, "Tab S9", mode);

    [Fact]
    public void AChangeComesBackAndTheOldVersionCanBeRestored()
    {
        var path = NewFile();
        var id = _store.Share(path, "tab").Id;
        var (state, hash) = Update(id, "two", DocumentStore.Hash(path));
        Assert.Equal(UpdateState.Saved, state);
        Assert.Equal("two", File.ReadAllText(path));
        Assert.Equal(DocumentStore.Hash(path), hash);

        Assert.True(_store.Restore(id, Assert.Single(_store.Find(id)!.Versions)));
        Assert.Equal("one", File.ReadAllText(path));
        // Restoring is undone the same way.
        Assert.Contains(_store.Find(id)!.Versions, version => version.Hash == hash);
        Assert.Single(Directory.GetFiles(_root));
    }

    [Fact]
    public void ChangesOnBothSidesTouchNothingUntilSomeoneChooses()
    {
        var path = NewFile();
        var id = _store.Share(path, "tab").Id;
        var start = DocumentStore.Hash(path);
        File.WriteAllText(path, "changed here");
        Assert.Equal(UpdateState.Conflict, Update(id, "changed there", start).State);
        Assert.Equal("changed here", File.ReadAllText(path));

        Update(id, "changed there", start, UpdateMode.Copy);
        Assert.Equal("changed here", File.ReadAllText(path));
        Assert.Equal("changed there", File.ReadAllText(Path.Combine(_root, "Report (Tab S9 2027-01-01 12.00).pdf")));

        Assert.Equal(UpdateState.Saved, Update(id, "changed there", start, UpdateMode.Replace).State);
        Assert.Equal("changed there", File.ReadAllText(path));
        Assert.Contains(_store.Find(id)!.Versions, version => version.Hash != start);
    }

    [Fact]
    public void AnOpenFileWaitsAndLaterSavesGoOnFromThere()
    {
        var path = NewFile();
        var id = _store.Share(path, "tab").Id;
        var start = DocumentStore.Hash(path);
        string? second;
        using (new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            var (state, first) = Update(id, "two", start);
            Assert.Equal(UpdateState.Waiting, state);
            // The next save builds on the waiting one, also after Pairly restarted.
            _store.Dispose();
            _store = Open();
            (state, second) = Update(id, "three", first!);
            Assert.Equal(UpdateState.Waiting, state);
            _store.ApplyPending();
            Assert.Equal(start, DocumentStore.Hash(path));
        }

        _store.ApplyPending();
        Assert.Equal("three", File.ReadAllText(path));
        Assert.Null(_store.Find(id)!.Pending);
        Assert.Equal(second, _store.Find(id)!.LastHash);
        Assert.Equal(start, Assert.Single(_store.Find(id)!.Versions).Hash);
    }

    [Fact]
    public void SavingHereWhileAChangeWaitsKeepsBoth()
    {
        var path = NewFile();
        var id = _store.Share(path, "tab").Id;
        string? copy = null;
        _store.Settled += (_, beside) => copy = beside;
        using (var open = new FileStream(path, FileMode.Open, FileAccess.ReadWrite, FileShare.Read))
        {
            Assert.Equal(UpdateState.Waiting, Update(id, "from the tablet", DocumentStore.Hash(path)).State);
            open.SetLength(0);
            open.Write("from this PC"u8);
        }

        _store.ApplyPending();
        Assert.Equal("from this PC", File.ReadAllText(path));
        Assert.Equal("from the tablet", File.ReadAllText(copy!));
    }

    [Fact]
    public void ManySavesInOneSittingKeepTheStateBeforeIt()
    {
        var path = NewFile();
        var id = _store.Share(path, "tab").Id;
        var hash = DocumentStore.Hash(path);
        foreach (var text in new[] { "a", "b", "c" })
        {
            hash = Update(id, text, hash!).Hash;
            _now += TimeSpan.FromMinutes(1);
        }

        Assert.Single(_store.Find(id)!.Versions);
        _now += TimeSpan.FromHours(1);
        Update(id, "later", hash!);
        Assert.Equal(2, _store.Find(id)!.Versions.Count);

        _now += TimeSpan.FromDays(31);
        _store.Prune();
        Assert.Null(_store.Find(id));
        Assert.Equal(["documents.dat"], Directory.GetFiles(Path.Combine(_root, "store")).Select(Path.GetFileName));
        Assert.Equal("later", File.ReadAllText(path));
    }

    [Fact]
    public void OnlyTheDeviceItWasSentToMayTouchADocument()
    {
        var id = _store.Share(NewFile(), "tab").Id;
        Assert.NotNull(_store.Authorize(id, "tab", _store.Token(id, "tab")));
        Assert.Null(_store.Authorize(id, "phone", _store.Token(id, "tab")));
        Assert.Null(_store.Authorize(id, "phone", _store.Token(id, "phone")));
        Assert.Null(_store.Authorize(id, "tab", "guess"));
        var other = _store.Share(NewFile(name: "Other.pdf"), "phone").Id;
        Assert.Null(_store.Authorize(other, "tab", _store.Token(other, "tab")));
    }

    [Fact]
    public void ABroughtDocumentAppearsWithItsFirstContentAndNeverOverAnother()
    {
        Directory.CreateDirectory(Path.Combine(_root, "inbox"));
        File.WriteAllText(Path.Combine(_root, "inbox", "Plan.pdf"), "someone else's");
        var record = _store.Create("../Plan.pdf", "tab");
        Assert.Equal(Path.Combine(_root, "inbox", "Plan (2).pdf"), record.Path);
        Assert.Equal(UpdateState.Saved, Update(record.Id, "mine", "").State);
        Assert.Equal("mine", File.ReadAllText(record.Path));
        Assert.Equal("someone else's", File.ReadAllText(Path.Combine(_root, "inbox", "Plan.pdf")));
        Assert.Throws<InvalidOperationException>(() => _store.Create("setup.exe", "tab"));
    }

    [Fact]
    public void AFileThatIsGoneIsNotBroughtBackUnasked()
    {
        var path = NewFile();
        var id = _store.Share(path, "tab").Id;
        var start = DocumentStore.Hash(path);
        File.Delete(path);
        Assert.Equal(UpdateState.Missing, Update(id, "two", start).State);
        Assert.False(File.Exists(path));
        Assert.Equal(UpdateState.Saved, Update(id, "two", start, UpdateMode.Replace).State);
        Assert.Equal("two", File.ReadAllText(path));
    }

    [Theory]
    [InlineData("Report.pdf - Adobe Acrobat", true)]
    [InlineData("Report - Word", true)]
    [InlineData("*Report.pdf – Editor", true)]
    [InlineData("Annual Report.pdf - Adobe Acrobat", false)]
    [InlineData("Report.pdf (SECURED) - Adobe Acrobat", true)]
    [InlineData("Viewer - Report.pdf", true)]
    [InlineData("Report.pdfx", false)]
    [InlineData("Reports - Word", false)]
    [InlineData("Word", false)]
    public void TitlesNameAFileOnlyExactly(string title, bool named) => Assert.Equal(named, DocumentFinder.Names(title, @"C:\x\Report.pdf"));

    [Fact]
    public void WithAnyDoubtNoFileIsNamed()
    {
        var start = new DateTime(2027, 1, 1, 10, 0, 0, DateTimeKind.Utc);
        RecentDocument one = new(@"C:\a\Report.pdf", start.AddMinutes(5)), two = new(@"C:\b\Report.pdf", start.AddMinutes(9));
        Assert.Equal(one.Path, DocumentFinder.Certain([one], _ => false, start));
        Assert.Null(DocumentFinder.Certain([one, two], _ => false, start));
        Assert.Equal(two.Path, DocumentFinder.Certain([one, two], path => path == two.Path, start));
        Assert.Null(DocumentFinder.Certain([one, two], _ => true, start));
        // Opened before this program even ran: it may show another file of that name.
        Assert.Null(DocumentFinder.Certain([one], _ => false, start.AddHours(1)));
        Assert.Null(DocumentFinder.Certain([one], _ => false, null));
    }

    [Theory]
    [InlineData("https://d.docs.live.net/abc123/Dokumente/My%20plan.docx", "https://d.docs.live.net/abc123", @"C:\OneDrive\Dokumente\My plan.docx")]
    [InlineData("https://firm.sharepoint.com/sites/x/Shared/a.xlsx", "https://firm.sharepoint.com/sites/x/Shared/", @"C:\OneDrive\a.xlsx")]
    [InlineData("https://elsewhere.com/a.xlsx", "https://firm.sharepoint.com/", null)]
    public void OfficeAddressesMapToTheSyncedFolder(string address, string root, string? path) =>
        Assert.Equal(path, OfficeDocuments.Mounted(address, root, @"C:\OneDrive"));

    [Fact]
    public void TheFileComesBeforeStreamingItsWindow()
    {
        var activity = new Activity("window:1", "pc", ActivityKind.WindowStream, "Report.pdf - Adobe Acrobat", new ActivityApp("Acrobat", "Acrobat"), DateTimeOffset.UtcNow,
            Window: new ActivityWindow("1", "Acrobat"), Document: new ActivityDocument("Report.pdf"));
        var options = AppMatcher.Options(activity, Platforms.Windows, Platforms.Android, [], canStream: true);
        Assert.Equal([ChoiceKinds.Document, ChoiceKinds.Stream], options.Select(option => option.Kind));
        Assert.DoesNotContain(AppMatcher.Options(activity with { Document = null }, Platforms.Windows, Platforms.Android, [], true), option => option.Kind == ChoiceKinds.Document);
    }
}
