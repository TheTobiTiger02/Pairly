using System.Net;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Caching.Memory;

namespace Pairly.Continuity.Tests;

public class CoordinationTests
{
    [Fact]
    public void HintsOnlyReturnTheObservedIpForTheMatchingKey()
    {
        using var cache = new MemoryCache(new MemoryCacheOptions { SizeLimit = 5 });
        var ctx = new DefaultHttpContext();
        ctx.Connection.RemoteIpAddress = IPAddress.Parse("::ffff:203.0.113.7");
        ctx.Request.Headers["X-Forwarded-For"] = "192.168.1.1";
        ctx.Request.Method = "PUT";
        var key = new string('A', 64);
        int? Status() => ((IStatusCodeHttpResult)AddressHints.Handle(ctx, cache)).StatusCode;
        ctx.Request.Headers["Pairly-Key"] = key;
        Assert.Equal(400, Status());
        ctx.Request.Scheme = "https";
        ctx.Request.Headers["Pairly-Key"] = "bad";
        Assert.Equal(400, Status());
        ctx.Request.Headers["Pairly-Key"] = key;
        Assert.Equal(204, Status());
        ctx.Request.Method = "GET";
        ctx.Request.Headers["Pairly-Key"] = new string('B', 64);
        Assert.Equal(404, Status());
        ctx.Request.Headers["Pairly-Key"] = key;
        Assert.Equal("203.0.113.7", ((Microsoft.AspNetCore.Http.HttpResults.ContentHttpResult)AddressHints.Handle(ctx, cache)).ResponseContent);
        Assert.Equal("no-store", ctx.Response.Headers.CacheControl.ToString());
    }
}
