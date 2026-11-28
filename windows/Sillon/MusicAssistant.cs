using System.IO;
using System.Net.WebSockets;
using System.Text;
using System.Text.Json.Nodes;

namespace Sillon;

public record MaPlayer(string Id, string Name, bool Available);

/// <summary>
/// Music Assistant (Home Assistant): its websocket API. The players read the songs from Sillon through their
/// Open Subsonic provider, with the same song ids.
/// </summary>
public static class MusicAssistant
{
    sealed class Session : IAsyncDisposable
    {
        readonly ClientWebSocket ws = new();
        int ids = 1;

        public async Task Open(Settings s)
        {
            var url = s.MaUrl.TrimEnd('/').Replace("https://", "wss://").Replace("http://", "ws://") + "/ws";
            using var cts = new CancellationTokenSource(10_000);
            await ws.ConnectAsync(new Uri(url), cts.Token);
            await Receive(); // server info
            if (!string.IsNullOrWhiteSpace(s.MaToken)) await Call("auth", new JsonObject { ["token"] = s.MaToken });
        }

        async Task<JsonNode?> Receive()
        {
            var buf = new byte[64 * 1024];
            using var ms = new MemoryStream();
            using var cts = new CancellationTokenSource(20_000);
            WebSocketReceiveResult r;
            do
            {
                r = await ws.ReceiveAsync(buf, cts.Token);
                ms.Write(buf, 0, r.Count);
            } while (!r.EndOfMessage);
            return JsonNode.Parse(Encoding.UTF8.GetString(ms.ToArray()));
        }

        public async Task<JsonNode?> Call(string command, JsonObject? args = null)
        {
            var id = (ids++).ToString();
            var msg = new JsonObject { ["message_id"] = id, ["command"] = command };
            if (args != null) msg["args"] = args;
            await ws.SendAsync(Encoding.UTF8.GetBytes(msg.ToJsonString()), WebSocketMessageType.Text, true, CancellationToken.None);
            for (var i = 0; i < 200; i++) // events can come in between: wait for our answer
            {
                var m = await Receive();
                if (m?["message_id"]?.ToString() != id) continue;
                if (m["error_code"] != null) throw new ApiException((m["details"] ?? m["message"] ?? m["error_code"])!.ToString());
                return m["result"];
            }
            throw new ApiException("pas de réponse");
        }

        public async ValueTask DisposeAsync()
        {
            try { await ws.CloseAsync(WebSocketCloseStatus.NormalClosure, null, CancellationToken.None); } catch { }
            ws.Dispose();
        }
    }

    static async Task<T> With<T>(Settings s, Func<Session, Task<T>> f)
    {
        await using var session = new Session();
        await session.Open(s);
        return await f(session);
    }

    public static Task<List<MaPlayer>> Players(Settings s) => With(s, async c =>
    {
        var list = new List<MaPlayer>();
        if (await c.Call("players/all") is JsonArray arr)
            foreach (var p in arr)
            {
                if (p == null) continue;
                string? S(string k) => p[k]?.ToString();
                if (S("enabled") == "false" || S("hidden") == "true" || S("hide_in_ui") == "true") continue;
                var id = S("player_id");
                if (id == null) continue;
                list.Add(new MaPlayer(id, S("display_name") ?? S("name") ?? "?", S("available") != "false"));
            }
        return list.OrderBy(p => p.Name, StringComparer.CurrentCultureIgnoreCase).ToList();
    });

    public static Task<bool> Play(Settings s, string playerId, List<string> songIds, long positionSec) => With(s, async c =>
    {
        var media = new JsonArray(songIds.Take(300).Select(id => (JsonNode)JsonValue.Create("opensubsonic://track/" + id)!).ToArray());
        await c.Call("player_queues/play_media", new JsonObject { ["queue_id"] = playerId, ["media"] = media, ["option"] = "replace" });
        if (positionSec > 3)
        {
            await Task.Delay(2500); // a start position is refused for a list: seek once it plays
            try { await c.Call("players/cmd/seek", new JsonObject { ["player_id"] = playerId, ["position"] = positionSec }); } catch { }
        }
        return true;
    });

    public static Task<bool> Command(Settings s, string playerId, string name) => With(s, async c =>
    {
        await c.Call("players/cmd/" + name, new JsonObject { ["player_id"] = playerId });
        return true;
    });
}
