using Microsoft.Extensions.Caching.Memory;
using System.Threading.RateLimiting;

// Bind directly to HTTPS. Never accept a client-supplied address or forwarded IP header.
var builder = WebApplication.CreateBuilder(args);
builder.Services.AddRateLimiter(options =>
{
    options.RejectionStatusCode = StatusCodes.Status429TooManyRequests;
    options.GlobalLimiter = PartitionedRateLimiter.Create<HttpContext, string>(ctx =>
        RateLimitPartition.GetFixedWindowLimiter(ctx.Connection.RemoteIpAddress?.ToString() ?? "", _ =>
            new FixedWindowRateLimiterOptions { PermitLimit = 100, Window = TimeSpan.FromMinutes(1) }));
});
var app = builder.Build();
app.UseRateLimiter();
using var cache = new MemoryCache(new MemoryCacheOptions { SizeLimit = 50000 });
app.MapMethods("/v1/address", ["GET", "PUT"], (HttpContext ctx) => AddressHints.Handle(ctx, cache));
app.Run();

public static class AddressHints
{
    public static IResult Handle(HttpContext ctx, IMemoryCache cache)
    {
        ctx.Response.Headers.CacheControl = "no-store";
        var key = ctx.Request.Headers["Pairly-Key"].ToString();
        var ip = ctx.Connection.RemoteIpAddress;
        if (!ctx.Request.IsHttps || ip == null || key.Length != 64 || !key.All(char.IsAsciiHexDigit))
            return Results.BadRequest();
        if (HttpMethods.IsPut(ctx.Request.Method))
        {
            if (ip.IsIPv4MappedToIPv6) ip = ip.MapToIPv4();
            if (ip.AddressFamily != System.Net.Sockets.AddressFamily.InterNetwork) return Results.BadRequest();
            cache.Set(key, ip.ToString(), new MemoryCacheEntryOptions().SetSize(1).SetAbsoluteExpiration(TimeSpan.FromMinutes(2)));
            return Results.NoContent();
        }
        return cache.TryGetValue<string>(key, out var address) ? Results.Text(address) : Results.NotFound();
    }
}
