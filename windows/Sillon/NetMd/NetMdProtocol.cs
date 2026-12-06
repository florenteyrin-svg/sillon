// Sillon — MiniDisc (NetMD) support.
// Ported to C# from netmd-js (https://github.com/cybercase/netmd-js), itself based on linux-minidisc.
// Copyright (C) netmd-js authors, linux-minidisc authors, Sillon contributors.
// This program is free software; you can redistribute it and/or modify it under the terms of the GNU General
// Public License as published by the Free Software Foundation; version 2 of the License (LICENSE-GPL-2.0.txt).
// It is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
// PARTICULAR PURPOSE.

using System.Globalization;
using System.Security.Cryptography;
using System.Text;

namespace Sillon.NetMd;

public class NetMdException(string message) : Exception(message);
public class NetMdRejected(string message) : NetMdException(message);
public class NetMdNotImplemented(string message) : NetMdException(message);

public enum Wireformat : byte { Pcm = 0x00, Lp2 = 0x94, Lp4 = 0xa8 }
public enum DiscFormat : byte { Lp4 = 0, Lp2 = 2, SpMono = 4, SpStereo = 6 }

/// <summary>The query language of netmd-js: hex bytes, and %b %w %d %q (numbers), %x %s %z %* (bytes), %B %W (BCD).</summary>
public static class Query
{
    static readonly Dictionary<char, int> Len = new() { ['b'] = 1, ['w'] = 2, ['d'] = 4, ['q'] = 8 };

    public static byte[] Format(string format, params object[] args)
    {
        var result = new List<byte>();
        char? half = null;
        char? endian = null;
        var argi = 0;
        var escaped = false;
        foreach (var c in format)
        {
            if (escaped)
            {
                if (endian == null && (c == '<' || c == '>')) { endian = c; continue; }
                escaped = false;
                var value = args[argi++];
                if (Len.TryGetValue(c, out var n))
                {
                    var v = Convert.ToUInt64(value, CultureInfo.InvariantCulture);
                    for (var b = n - 1; b >= 0; b--)
                    {
                        var shift = endian == '<' ? n - 1 - b : b;
                        result.Add((byte)((v >> (shift * 8)) & 0xff));
                    }
                    endian = null;
                }
                else if (c == 'x' || c == 's' || c == 'z')
                {
                    var bytes = (byte[])value;
                    var length = bytes.Length + (c == 's' ? 1 : 0);
                    if (c != 'z') result.Add((byte)((length >> 8) & 0xff));
                    result.Add((byte)(length & 0xff));
                    result.AddRange(bytes);
                    if (c == 's') result.Add(0);
                }
                else if (c == '*') result.AddRange((byte[])value);
                else if (c == 'B' || c == 'W')
                {
                    var bcd = ToBcd(Convert.ToInt32(value, CultureInfo.InvariantCulture));
                    if (c == 'W') result.Add((byte)((bcd >> 8) & 0xff));
                    result.Add((byte)(bcd & 0xff));
                }
                else throw new ArgumentException("Unrecognized format char " + c);
                continue;
            }
            if (c == '%') { escaped = true; continue; }
            if (c == ' ') continue;
            if (half == null) half = c;
            else { result.Add(byte.Parse(new string(new[] { half.Value, c }), NumberStyles.HexNumber)); half = null; }
        }
        return result.ToArray();
    }

    /// <summary>Reads a reply against a format. Numbers come back as ulong, BCD as int, byte runs as byte[].</summary>
    public static List<object> Scan(byte[] input, string format)
    {
        var result = new List<object>();
        var pos = 0;
        char? half = null;
        char? endian = null;
        var escaped = false;
        byte Next() => pos < input.Length ? input[pos++] : throw new NetMdException($"Réponse trop courte ({format})");
        foreach (var c in format)
        {
            if (escaped)
            {
                if (endian == null && (c == '<' || c == '>')) { endian = c; continue; }
                escaped = false;
                if (c == '?') { if (pos < input.Length) pos++; continue; } // like netmd-js: a missing optional byte is fine (MZ-N707)
                if (Len.TryGetValue(c, out var n))
                {
                    ulong v = 0;
                    for (var b = n - 1; b >= 0; b--)
                    {
                        var shift = endian == '<' ? n - 1 - b : b;
                        v |= (ulong)Next() << (shift * 8);
                    }
                    endian = null;
                    result.Add(v);
                }
                else if (c == 's' || c == 'x' || c == 'z')
                {
                    var length = c == 'z' ? Next() : (Next() << 8) | Next();
                    length = Math.Min(length, input.Length - pos);
                    result.Add(input[pos..(pos + length)]);
                    pos += length;
                }
                else if (c == '*' || c == '#') { result.Add(input[pos..]); pos = input.Length; }
                else if (c == 'B') result.Add(FromBcd(Next()));
                else if (c == 'W') result.Add(FromBcd((Next() << 8) | Next()));
                else throw new ArgumentException("Unrecognized format char " + c);
                continue;
            }
            if (c == '%') { escaped = true; continue; }
            if (c == ' ') continue;
            if (half == null) half = c;
            else
            {
                var expected = byte.Parse(new string(new[] { half.Value, c }), NumberStyles.HexNumber);
                var got = Next();
                if (expected != got) throw new NetMdException($"Réponse inattendue à l'octet {pos - 1} : {expected:x2} attendu, {got:x2} reçu ({format})");
                half = null;
            }
        }
        if (pos != input.Length) throw new NetMdException($"{input.Length - pos} octets de trop dans la réponse ({format})");
        return result;
    }

    public static int FromBcd(int bcd)
    {
        int value = 0, mult = 1;
        while (bcd != 0) { value += (bcd & 0xf) * mult; bcd >>= 4; mult *= 10; }
        return value;
    }

    public static int ToBcd(int value)
    {
        int bcd = 0, nibble = 0;
        while (value != 0) { bcd |= (value % 10) << (4 * nibble); value /= 10; nibble++; }
        return bcd;
    }

    public static string Hex(byte[] b) => Convert.ToHexString(b).ToLowerInvariant();
}

/// <summary>The NetMD commands (AV/C over vendor USB requests), as netmd-js sends them.</summary>
public sealed class NetMdInterface(WinUsbDevice dev, Action<string> log) : IDisposable
{
    public WinUsbDevice Device => dev;

    const byte StatusControl = 0x00, StatusSpecificInquiry = 0x02;
    const byte NotImplemented = 0x08, Accepted = 0x09, Rejected = 0x0a, Implemented = 0x0c, Interim = 0x0f;

    // ---- USB layer (netmd.ts) ----

    int ReplyLength() => dev.ControlIn(0x01, 4) is { Length: >= 3 } r ? r[2] : 0;

    public void Init()
    {
        if (ReplyLength() > 0) RawReadReply();
    }

    byte[] RawReadReply()
    {
        var len = ReplyLength();
        var i = 0;
        var start = DateTime.UtcNow;
        while (len == 0)
        {
            Thread.Sleep(Math.Min(10 * (1 << Math.Min(i, 10)), 500));
            len = ReplyLength();
            i++;
            if (DateTime.UtcNow - start > TimeSpan.FromMinutes(10)) throw new NetMdException("Le lecteur ne répond plus.");
        }
        var data = dev.ControlIn(0x81, len);
        ReplyLength();
        return data;
    }

    // ---- interface layer (netmd-interface.ts) ----

    public byte[] SendQuery(byte[] query, bool test = false, bool acceptInterim = false)
    {
        var cmd = new byte[query.Length + 1];
        cmd[0] = test ? StatusSpecificInquiry : StatusControl;
        Buffer.BlockCopy(query, 0, cmd, 1, query.Length);
        dev.ControlOut(0x80, cmd);
        return ReadReply(acceptInterim);
    }

    public byte[] ReadReply(bool acceptInterim = false)
    {
        for (var attempt = 0; attempt < 4; attempt++)
        {
            var data = RawReadReply();
            if (data.Length == 0) throw new NetMdException("Réponse vide du lecteur");
            var status = data[0];
            if (status == NotImplemented) throw new NetMdNotImplemented("Commande non prise en charge par le lecteur");
            if (status == Rejected) throw new NetMdRejected("Refusé par le lecteur (" + Query.Hex(data) + ")");
            if (status == Interim && !acceptInterim)
            {
                Thread.Sleep(100 * ((1 << attempt) - 1));
                continue;
            }
            return data[1..];
        }
        throw new NetMdRejected("Le lecteur reste occupé");
    }

    byte[] Q(string format, params object[] args) => SendQuery(Query.Format(format, args));

    void Descriptor(string descriptor, string action)
    {
        try { Q($"1808 {descriptor} {action} 00"); }
        catch (Exception e) { log($"descriptor {descriptor} {action}: {e.Message}"); }
    }

    const string DiscTitleTD = "10 1801", AudioUTOC1TD = "10 1802", AudioContentsTD = "10 1001", RootTD = "10 1000", OperatingStatusBlock = "80 00";
    const string OpenRead = "01", OpenWrite = "03", Close = "00";

    public void Acquire() => Query.Scan(Q("ff 010c ffff ffff ffff ffff ffff ffff"), "ff 010c ffff ffff ffff ffff ffff ffff");
    public void Release() => Query.Scan(Q("ff 0100 ffff ffff ffff ffff ffff ffff"), "ff 0100 ffff ffff ffff ffff ffff ffff");

    public byte[] GetStatus()
    {
        Descriptor(OperatingStatusBlock, OpenRead);
        var r = Q("1809 8001 0230 8800 0030 8804 00 ff00 00000000");
        var res = Query.Scan(r, "1809 8001 0230 8800 0030 8804 00 1000 00090000 %x");
        Descriptor(OperatingStatusBlock, Close);
        return (byte[])res[0];
    }

    byte[] PlaybackStatus2()
    {
        Descriptor(OperatingStatusBlock, OpenRead);
        var r = Q("1809 8001 0330 %w 0030 8805 0030 %w 00 ff00 00000000", 0x8802, 0x8806);
        var res = Query.Scan(r, "1809 8001 0330 %?%? %?%? %?%? %?%? %?%? %? 1000 00%?0000 %x %?");
        Descriptor(OperatingStatusBlock, Close);
        return (byte[])res[0];
    }

    public enum State { Ready, Playing, Paused, FastForward, Rewind, ReadingToc, NoDisc, DiscBlank, ReadyForTransfer, Unknown }

    public (bool discPresent, State state) DeviceStatus()
    {
        var status = GetStatus();
        var present0 = status.Length > 4 && status[4] != 0x80;
        byte[] p2;
        try { p2 = PlaybackStatus2(); }
        catch (Exception e)
        {
            // Older recorders answer this one differently: the general status is enough
            log("état de lecture illisible (" + e.Message + "), on se fie à l'état général");
            return (present0, present0 ? State.Ready : State.NoDisc);
        }
        var op = p2.Length >= 6 ? (p2[4] << 8) | p2[5] : 0;
        var state = op switch
        {
            50687 => State.Ready, 50037 => State.Playing, 50045 => State.Paused, 49983 => State.FastForward, 49999 => State.Rewind,
            65315 => State.ReadingToc, 65296 => State.NoDisc, 65535 => State.DiscBlank, 65319 => State.ReadyForTransfer, _ => State.Unknown,
        };
        var present = status.Length > 4 && status[4] != 0x80;
        if (state == State.Playing && !present) state = State.Ready;
        return (present && state != State.ReadingToc && state != State.NoDisc, state);
    }

    public void Stop()
    {
        try { Query.Scan(Q("18c5 ff 00000000"), "18c5 00 00000000"); } catch { }
    }

    /// <summary>Erases one track (numbers from 0); the following tracks move up by one.</summary>
    public void EraseTrack(int track) => Q("1840 ff01 00 201001 %w", track);

    /// <summary>Erases the whole disc (all tracks and titles).</summary>
    public void EraseDisc() => Query.Scan(Q("1840 ff 0000"), "1840 00 0000");

    public int DiscFlags()
    {
        Descriptor(RootTD, OpenRead);
        var res = Query.Scan(Q("1806 01101000 ff00 0001000b"), "1806 01101000 1000 0001000b %b");
        Descriptor(RootTD, Close);
        return (int)(ulong)res[0];
    }

    public int TrackCount()
    {
        Descriptor(AudioContentsTD, OpenRead);
        var res = Query.Scan(Q("1806 02101001 3000 1000 ff00 00000000"), "1806 02101001 %?%? %?%? 1000 00%?0000 0006 0010000200%b");
        Descriptor(AudioContentsTD, Close);
        return (int)(ulong)res[0];
    }

    /// <summary>The disc title area as stored (it also holds the groups, "0;Title//1-3;Group//").</summary>
    public byte[] RawDiscTitle()
    {
        Descriptor(AudioContentsTD, OpenRead);
        Descriptor(DiscTitleTD, OpenRead);
        int done = 0, remaining = 0, total = 1;
        var result = new List<byte>();
        while (done < total)
        {
            var r = Q("1806 02201801 00%b 3000 0a00 ff00 %w%w", 0, remaining, done);
            int chunkSize;
            if (remaining == 0)
            {
                var res = Query.Scan(r, "1806 02201801 00%? 3000 0a00 1000 %w0000 %?%?000a %w %*");
                chunkSize = (int)(ulong)res[0] - 6;
                total = (int)(ulong)res[1];
                result.AddRange((byte[])res[2]);
            }
            else
            {
                var res = Query.Scan(r, "1806 02201801 00%? 3000 0a00 1000 %w%?%? %*");
                chunkSize = (int)(ulong)res[0];
                result.AddRange((byte[])res[1]);
            }
            if (chunkSize <= 0) break;
            done += chunkSize;
            remaining = total - done;
        }
        Descriptor(DiscTitleTD, Close);
        Descriptor(AudioContentsTD, Close);
        return result.ToArray();
    }

    public static string Decode(byte[] b)
    {
        try { return Encoding.GetEncoding(932).GetString(b); } catch { return Encoding.Latin1.GetString(b); }
    }

    public string DiscTitle()
    {
        var title = Decode(RawDiscTitle());
        if (title.EndsWith("//"))
        {
            var first = title.Split("//")[0];
            return first.StartsWith("0;") ? first[2..] : "";
        }
        return title;
    }

    public byte[] RawTrackTitle(int track)
    {
        Descriptor(AudioUTOC1TD, OpenRead);
        try
        {
            var r = Q("1806 022018%b %w 3000 0a00 ff00 00000000", 2, track);
            return (byte[])Query.Scan(r, "1806 022018%? %?%? %?%? %?%? 1000 00%?0000 00%?000a %x")[0];
        }
        finally { Descriptor(AudioUTOC1TD, Close); }
    }

    public int TrackLengthSeconds(int track)
    {
        Descriptor(AudioContentsTD, OpenRead);
        try
        {
            var r = Q("1806 02201001 %w %w %w ff00 00000000", track, 0x3000, 0x0100);
            var raw = (byte[])Query.Scan(r, "1806 02201001 %?%? %?%? %?%? 1000 00%?0000 %x")[0];
            var t = Query.Scan(raw, "0001 0006 0000 %B %B %B %B");
            return ((int)t[0] * 60 + (int)t[1]) * 60 + (int)t[2];
        }
        finally { Descriptor(AudioContentsTD, Close); }
    }

    /// <summary>Used, total and free time, in SP seconds.</summary>
    public (int used, int total, int left) Capacity()
    {
        Descriptor(RootTD, OpenRead);
        var r = Q("1806 02101000 3080 0300 ff00 00000000");
        var res = Query.Scan(r, "1806 02101000 3080 0300 1000 001d0000 001b %?03 0017 8000 0005 %W %B %B %B 0005 %W %B %B %B 0005 %W %B %B %B");
        Descriptor(RootTD, Close);
        double Frames(int i) => (((int)res[i] * 60 + (int)res[i + 1]) * 60 + (int)res[i + 2]) * 512.0 + (int)res[i + 3];
        double used = Frames(0), total = Frames(4), left = Frames(8);
        // Some recorders report the time of the current recording mode (Sharp)
        while (total > 512 * 60 * 82) { used /= 2; total /= 2; left /= 2; }
        return ((int)(used / 512), (int)(total / 512), (int)(left / 512));
    }

    /// <summary>Only plain characters: the recorder shows ASCII (accents are dropped: "é" becomes "e").</summary>
    public static string Sanitize(string s, int max = 120)
    {
        foreach (var (a, b) in new[] { ("œ", "oe"), ("Œ", "OE"), ("æ", "ae"), ("Æ", "AE"), ("ß", "ss"), ("…", "...") }) s = s.Replace(a, b);
        var norm = s.Normalize(NormalizationForm.FormD);
        var sb = new StringBuilder();
        foreach (var ch in norm)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(ch) == UnicodeCategory.NonSpacingMark) continue;
            var c = ch switch { '’' or '‘' or '`' => '\'', '“' or '”' => '"', '–' or '—' or '‐' or '‑' or '−' => '-', 'ø' => 'o', 'Ø' => 'O', _ => ch };
            if (c >= 0x20 && c < 0x7f) sb.Append(c);
            else if (char.IsWhiteSpace(c)) sb.Append(' ');
        }
        var r = sb.ToString().Trim();
        while (r.Contains("  ")) r = r.Replace("  ", " ");
        return r.Length > max ? r[..max] : r;
    }

    public void SetDiscTitle(string title, bool dropGroups = false)
    {
        var currentRaw = RawDiscTitle();
        var current = Encoding.ASCII.GetString(currentRaw);
        title = Sanitize(title, 100);
        // Keep the groups if the disc has some: only the "0;" entry changes
        var full = title;
        if (current.EndsWith("//") && !dropGroups)
        {
            var parts = current.Split("//").Where(p => p.Length > 0 && !p.StartsWith("0;")).ToList();
            full = (title.Length > 0 ? "0;" + title + "//" : "") + string.Join("", parts.Select(p => p + "//"));
        }
        if (full == current) return;
        var bytes = Encoding.ASCII.GetBytes(full);
        Descriptor(DiscTitleTD, Close);
        Descriptor(DiscTitleTD, OpenWrite);
        var r = Q("1807 02201801 00%b 3000 0a00 5000 %w 0000 %w %*", 0, bytes.Length, currentRaw.Length, bytes);
        Query.Scan(r, "1807 02201801 00%? 3000 0a00 5000 %?%? 0000 %?%?");
        Descriptor(DiscTitleTD, Close);
        Descriptor(DiscTitleTD, OpenRead);
        Descriptor(DiscTitleTD, Close);
    }

    public void SetTrackTitle(int track, string title)
    {
        title = Sanitize(title);
        var bytes = Encoding.ASCII.GetBytes(title);
        int oldLen;
        try
        {
            var cur = RawTrackTitle(track);
            if (cur.AsSpan().SequenceEqual(bytes)) return;
            oldLen = cur.Length;
        }
        catch (NetMdRejected) { oldLen = 0; }
        Descriptor(AudioUTOC1TD, OpenWrite);
        var r = Q("1807 022018%b %w 3000 0a00 5000 %w 0000 %w %*", 2, track, bytes.Length, oldLen, bytes);
        Query.Scan(r, "1807 022018%? %?%? 3000 0a00 5000 %?%? 0000 %?%?");
        Descriptor(AudioUTOC1TD, Close);
    }

    // ---- secure session (track upload) ----

    public void DisableNewTrackProtection(int val) => Query.Scan(Q("1800 080046 f0030103 2b ff %w", val), "1800 080046 f0030103 2b 00 %?%?");
    public void EnterSecureSession() => Query.Scan(Q("1800 080046 f0030103 80 ff"), "1800 080046 f0030103 80 00");
    public void LeaveSecureSession() => Query.Scan(Q("1800 080046 f0030103 81 ff"), "1800 080046 f0030103 81 00");
    public byte[] LeafId() => (byte[])Query.Scan(Q("1800 080046 f0030103 11 ff"), "1800 080046 f0030103 11 00 %*")[0];

    public void SendKeyData(uint ekbId, byte[][] chain, int depth, byte[] signature)
    {
        var databytes = 16 + 16 * chain.Length + 24;
        var keys = chain.SelectMany(k => k).ToArray();
        var r = Q("1800 080046 f0030103 12 ff %w 0000 %w %d %d %d 00000000 %* %*", databytes, databytes, chain.Length, depth, ekbId, keys, signature);
        Query.Scan(r, "1800 080046 f0030103 12 01 %?%? %?%?%?%?");
    }

    public byte[] SessionKeyExchange(byte[] hostNonce) =>
        (byte[])Query.Scan(Q("1800 080046 f0030103 20 ff 000000 %*", hostNonce), "1800 080046 f0030103 20 %? 000000 %#")[0];

    public void SessionKeyForget() => Query.Scan(Q("1800 080046 f0030103 21 ff 000000"), "1800 080046 f0030103 21 00 000000");

    public void SetupDownload(byte[] contentId, byte[] kek, byte[] sessionKey)
    {
        var message = new byte[] { 1, 1, 1, 1 }.Concat(contentId).Concat(kek).ToArray();
        var enc = Crypto.DesCbc(sessionKey, new byte[8], message);
        Query.Scan(Q("1800 080046 f0030103 22 ff 0000 %*", enc), "1800 080046 f0030103 22 00 0000");
    }

    public void CommitTrack(int track, byte[] sessionKey)
    {
        var auth = Crypto.DesEcb(sessionKey, new byte[8]);
        Query.Scan(Q("1800 080046 f0030103 48 ff 00 1001 %w %*", track, auth), "1800 080046 f0030103 48 00 00 1001 %?%?");
    }

    /// <summary>Sends one encrypted track; returns the new track's number.</summary>
    public int SendTrack(Wireformat wire, DiscFormat disc, int frames, byte[] encrypted, byte[] key, byte[] iv, Action<long, long>? progress, CancellationToken ct)
    {
        Thread.Sleep(200);
        var pktSize = encrypted.Length;
        var totalBytes = pktSize + 24;
        var r = SendQuery(Query.Format("1800 080046 f0030103 28 ff 000100 1001 ffff 00 %b %b %d %d", (byte)wire, (byte)disc, frames, totalBytes), false, true);
        Query.Scan(r, "1800 080046 f0030103 28 00 000100 1001 %?%? 00 %*");
        Thread.Sleep(200);

        // First packet: 4 zero bytes, the size (big-endian), the key and the IV, then the data
        const int chunk = 0x10000;
        var head = new byte[24];
        head[4] = (byte)(pktSize >> 24); head[5] = (byte)(pktSize >> 16); head[6] = (byte)(pktSize >> 8); head[7] = (byte)pktSize;
        Buffer.BlockCopy(key, 0, head, 8, 8);
        Buffer.BlockCopy(iv, 0, head, 16, 8);
        var firstLen = Math.Min(chunk - 24, pktSize);
        var first = new byte[24 + firstLen];
        Buffer.BlockCopy(head, 0, first, 0, 24);
        Buffer.BlockCopy(encrypted, 0, first, 24, firstLen);
        dev.BulkWrite(first, 0, first.Length);
        long written = firstLen;
        progress?.Invoke(written, pktSize);
        while (written < pktSize)
        {
            ct.ThrowIfCancellationRequested();
            var n = (int)Math.Min(chunk, pktSize - written);
            dev.BulkWrite(encrypted, (int)written, n);
            written += n;
            progress?.Invoke(written, pktSize);
        }

        r = ReadReply();
        ReplyLength();
        var res = Query.Scan(r, "1800 080046 f0030103 28 00 000100 1001 %w 00 %?%? %?%?%?%? %?%?%?%? %*");
        return (int)(ulong)res[0];
    }

    public void Dispose() => dev.Dispose();
}

/// <summary>DES helpers, the way netmd-js uses them.</summary>
public static class Crypto
{
    static DES Des(byte[] key)
    {
        var d = DES.Create();
        d.Key = key;
        return d;
    }

    public static byte[] DesCbc(byte[] key, byte[] iv, byte[] data) { using var d = Des(key); return d.EncryptCbc(data, iv, PaddingMode.None); }
    public static byte[] DesEcb(byte[] key, byte[] data) { using var d = Des(key); return d.EncryptEcb(data, PaddingMode.None); }
    public static byte[] DesEcbDecrypt(byte[] key, byte[] data) { using var d = Des(key); return d.DecryptEcb(data, PaddingMode.None); }

    /// <summary>ISO 9797-1 MAC algorithm 3 ("retail MAC") over 16 bytes, as netmd-js computes the session key.</summary>
    public static byte[] RetailMac(byte[] key, byte[] value)
    {
        var subA = key[..8];
        var beginning = value[..^8];
        var end = value[^8..];
        var step1 = DesCbc(subA, new byte[8], beginning);
        var iv2 = step1[^8..];
        using var t = TripleDES.Create();
        t.Key = key.Length == 16 ? key.Concat(key[..8]).ToArray() : key; // 2-key 3DES: K3 = K1
        return t.EncryptCbc(end, iv2, PaddingMode.None)[..8];
    }

    public static byte[] RandomDesKey()
    {
        while (true)
        {
            var k = RandomNumberGenerator.GetBytes(8);
            if (!DES.IsWeakKey(k) && !DES.IsSemiWeakKey(k)) return k;
        }
    }
}

/// <summary>Uploading tracks: the secure session of netmd-js (MDSession / download()).</summary>
public static class Upload
{
    // The open-source EKB (netmd-js EKBOpenSource) and the fixed content id / key encryption key of MDTrack
    static readonly byte[] RootKey = { 0x12, 0x34, 0x56, 0x78, 0x9a, 0xbc, 0xde, 0xf0, 0x0f, 0xed, 0xcb, 0xa9, 0x87, 0x65, 0x43, 0x21 };
    const uint EkbId = 0x26422642;
    static readonly byte[][] Chain =
    {
        new byte[] { 0x25, 0x45, 0x06, 0x4d, 0xea, 0xca, 0x14, 0xf9, 0x96, 0xbd, 0xc8, 0xa4, 0x06, 0xc2, 0x2b, 0x81 },
        new byte[] { 0xfb, 0x60, 0xbd, 0xdd, 0x0d, 0xbc, 0xab, 0x84, 0x8a, 0x00, 0x5e, 0x03, 0x19, 0x4d, 0x3e, 0xda },
    };
    const int Depth = 9;
    static readonly byte[] Signature =
    {
        0x8f, 0x2b, 0xc3, 0x52, 0xe8, 0x6c, 0x5e, 0xd3, 0x06, 0xdc, 0xae, 0x18,
        0xd2, 0xf3, 0x8c, 0x7f, 0x89, 0xb5, 0xe1, 0x85, 0x55, 0xa1, 0x05, 0xea,
    };
    static readonly byte[] ContentId =
    {
        0x01, 0x0f, 0x50, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x48,
        0xa2, 0x8d, 0x3e, 0x1a, 0x3b, 0x0c, 0x44, 0xaf, 0x2f, 0xa0,
    };
    static readonly byte[] Kek = { 0x14, 0xe3, 0x83, 0x4e, 0xe2, 0xd3, 0xcc, 0xa5 };

    public static int FrameSize(Wireformat w) => w switch { Wireformat.Pcm => 2048, Wireformat.Lp2 => 192, _ => 96 };
    public static DiscFormat DiscFor(Wireformat w) => w switch { Wireformat.Pcm => DiscFormat.SpStereo, Wireformat.Lp2 => DiscFormat.Lp2, _ => DiscFormat.Lp4 };

    /// <summary>Sends one track and names it. Returns its number on the disc (from 0).</summary>
    public static int Track(NetMdInterface md, Wireformat wire, byte[] data, string title, Action<string> log, Action<long, long>? progress, CancellationToken ct)
    {
        // Pad to a whole number of frames
        var frameSize = FrameSize(wire);
        if (data.Length % frameSize != 0) Array.Resize(ref data, data.Length + frameSize - data.Length % frameSize);
        var frames = data.Length / frameSize;

        // prepareDownload: wait until the recorder is idle
        var waitStart = DateTime.UtcNow;
        while (true)
        {
            var (_, state) = md.DeviceStatus();
            if (state is NetMdInterface.State.Ready or NetMdInterface.State.DiscBlank) break;
            if (DateTime.UtcNow - waitStart > TimeSpan.FromSeconds(30)) { log("état du lecteur : " + state + ", on continue"); break; }
            Thread.Sleep(200);
        }
        try { md.SessionKeyForget(); md.LeaveSecureSession(); } catch { }
        md.Acquire();
        try { md.DisableNewTrackProtection(1); } catch (Exception e) { log("disableNewTrackProtection : " + e.Message); }

        // MDSession.init
        md.EnterSecureSession();
        byte[]? sessionKey = null;
        try
        {
            var leaf = md.LeafId();
            log("leaf id " + Query.Hex(leaf));
            md.SendKeyData(EkbId, Chain, Depth, Signature);
            var hostNonce = RandomNumberGenerator.GetBytes(8);
            var devNonce = md.SessionKeyExchange(hostNonce);
            sessionKey = Crypto.RetailMac(RootKey, hostNonce.Concat(devNonce).ToArray());

            // downloadTrack
            md.SetupDownload(ContentId, Kek, sessionKey);
            var rawKey = Crypto.RandomDesKey();
            var key = Crypto.DesEcbDecrypt(Kek, rawKey);
            var iv = new byte[8];
            var encrypted = Crypto.DesCbc(rawKey, iv, data);
            log($"envoi {wire} : {frames} trames, {data.Length} octets");
            var track = md.SendTrack(wire, DiscFor(wire), frames, encrypted, key, iv, progress, ct);
            log("piste " + (track + 1) + " écrite");
            try { md.SetTrackTitle(track, title); } catch (Exception e) { log("titre de la piste : " + e.Message); }
            md.CommitTrack(track, sessionKey);
            return track;
        }
        finally
        {
            if (sessionKey != null) { try { md.SessionKeyForget(); } catch { } }
            try { md.LeaveSecureSession(); } catch (Exception e) { log("leaveSecureSession : " + e.Message); }
            try { md.Release(); } catch (Exception e) { log("release : " + e.Message); }
        }
    }
}
