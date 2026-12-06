// Sillon — MiniDisc (NetMD) support.
// Copyright (C) Sillon contributors. This file is part of the Sillon Windows app, distributed under the
// GNU General Public License version 2 (see LICENSE-GPL-2.0.txt next to the app).

using System.ComponentModel;
using System.IO;
using System.Runtime.InteropServices;
using Microsoft.Win32;
using Microsoft.Win32.SafeHandles;

namespace Sillon.NetMd;

/// <summary>
/// The recorder seen through Windows' generic USB driver (WinUSB). The recorder must use that driver: it is
/// installed once with Zadig (Sony's own driver is not WinUSB). Only the calls NetMD needs are here:
/// vendor control transfers and the two bulk pipes.
/// </summary>
public sealed class WinUsbDevice : IDisposable
{
    public string Path { get; }
    public ushort VendorId { get; }
    public ushort ProductId { get; }

    readonly SafeFileHandle file;
    IntPtr usb;

    WinUsbDevice(string path, ushort vid, ushort pid, SafeFileHandle file, IntPtr usb)
    {
        Path = path; VendorId = vid; ProductId = pid; this.file = file; this.usb = usb;
    }

    /// <summary>A NetMD recorder seen by Windows, with the driver it uses.</summary>
    public record Found(string Path, ushort VendorId, ushort ProductId, string Name, string? Service);

    // GUID_DEVINTERFACE_USB_DEVICE: every USB device has it, whatever its driver.
    static readonly Guid UsbDeviceInterface = new("A5DCBF10-6530-11D2-901F-00C04FB951ED");

    /// <summary>The NetMD recorders plugged in (known Sony, Sharp, Panasonic… ids).</summary>
    public static List<Found> List()
    {
        var result = new List<Found>();
        foreach (var (path, service, regGuids) in Interfaces(UsbDeviceInterface, readDriver: true))
        {
            if (!ParseIds(path, out var vid, out var pid)) continue;
            var known = NetMdIds.Find(vid, pid);
            if (known == null) continue;
            // A WinUSB device made by Zadig also has its own interface: prefer it when Windows lists it
            var best = path;
            foreach (var g in regGuids)
                foreach (var (p2, _, _) in Interfaces(g, readDriver: false))
                    if (ParseIds(p2, out var v2, out var pi2) && v2 == vid && pi2 == pid) { best = p2; break; }
            result.Add(new Found(best, vid, pid, known, service));
        }
        return result;
    }

    public static WinUsbDevice Open(Found f)
    {
        var h = CreateFile(f.Path, GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, IntPtr.Zero, OPEN_EXISTING,
            FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OVERLAPPED, IntPtr.Zero);
        if (h.IsInvalid)
        {
            var err = Marshal.GetLastWin32Error();
            h.Dispose();
            throw new IOException(err == 5
                ? "Le lecteur est déjà utilisé par une autre application (ferme Web MiniDisc, SonicStage…)."
                : $"Impossible d'ouvrir le lecteur ({new Win32Exception(err).Message}).");
        }
        if (!WinUsb_Initialize(h, out var usb))
        {
            var err = Marshal.GetLastWin32Error();
            h.Dispose();
            throw new IOException($"Windows ne laisse pas Sillon parler au lecteur : il lui faut le pilote WinUSB (à installer avec Zadig). [{err}]");
        }
        var d = new WinUsbDevice(f.Path, f.VendorId, f.ProductId, h, usb);
        d.SetTimeout(0x00, 5000);
        d.SetTimeout(BulkOut, 60000);
        d.SetTimeout(BulkIn, 60000);
        return d;
    }

    public const byte BulkOut = 0x02, BulkIn = 0x81;

    void SetTimeout(byte pipe, uint ms)
    {
        WinUsb_SetPipePolicy(usb, pipe, PIPE_TRANSFER_TIMEOUT, 4, ref ms);
    }

    /// <summary>Vendor request to the interface, host to device.</summary>
    public void ControlOut(byte request, byte[] data)
    {
        var setup = new SetupPacket { RequestType = 0x41, Request = request, Value = 0, Index = 0, Length = (ushort)data.Length };
        if (!WinUsb_ControlTransfer(usb, setup, data, (uint)data.Length, out _, IntPtr.Zero))
            throw new IOException($"Envoi au lecteur impossible ({new Win32Exception(Marshal.GetLastWin32Error()).Message}).");
    }

    /// <summary>Vendor request to the interface, device to host.</summary>
    public byte[] ControlIn(byte request, int length)
    {
        var buf = new byte[length];
        var setup = new SetupPacket { RequestType = 0xC1, Request = request, Value = 0, Index = 0, Length = (ushort)length };
        if (!WinUsb_ControlTransfer(usb, setup, buf, (uint)length, out var got, IntPtr.Zero))
            throw new IOException($"Lecture du lecteur impossible ({new Win32Exception(Marshal.GetLastWin32Error()).Message}).");
        if (got < length) Array.Resize(ref buf, (int)got);
        return buf;
    }

    public void BulkWrite(byte[] data, int offset, int count)
    {
        var chunk = new byte[count];
        Buffer.BlockCopy(data, offset, chunk, 0, count);
        var done = 0;
        while (done < count)
        {
            var part = done == 0 ? chunk : chunk[done..];
            if (!WinUsb_WritePipe(usb, BulkOut, part, (uint)part.Length, out var written, IntPtr.Zero))
                throw new IOException($"Transfert vers le lecteur interrompu ({new Win32Exception(Marshal.GetLastWin32Error()).Message}).");
            if (written == 0) throw new IOException("Le lecteur n'accepte plus de données.");
            done += (int)written;
        }
    }

    public void Dispose()
    {
        if (usb != IntPtr.Zero) { WinUsb_Free(usb); usb = IntPtr.Zero; }
        file.Dispose();
    }

    // ---- enumeration ----

    static bool ParseIds(string path, out ushort vid, out ushort pid)
    {
        vid = pid = 0;
        var p = path.ToLowerInvariant();
        var v = p.IndexOf("vid_", StringComparison.Ordinal);
        var d = p.IndexOf("pid_", StringComparison.Ordinal);
        if (v < 0 || d < 0 || v + 8 > p.Length || d + 8 > p.Length) return false;
        return ushort.TryParse(p.AsSpan(v + 4, 4), System.Globalization.NumberStyles.HexNumber, null, out vid)
            && ushort.TryParse(p.AsSpan(d + 4, 4), System.Globalization.NumberStyles.HexNumber, null, out pid);
    }

    static List<(string path, string? service, List<Guid> regGuids)> Interfaces(Guid guid, bool readDriver)
    {
        var list = new List<(string, string?, List<Guid>)>();
        var set = SetupDiGetClassDevs(ref guid, IntPtr.Zero, IntPtr.Zero, DIGCF_PRESENT | DIGCF_DEVICEINTERFACE);
        if (set == IntPtr.Zero || set == new IntPtr(-1)) return list;
        try
        {
            for (uint i = 0; ; i++)
            {
                var ifData = new SpDeviceInterfaceData { cbSize = Marshal.SizeOf<SpDeviceInterfaceData>() };
                if (!SetupDiEnumDeviceInterfaces(set, IntPtr.Zero, ref guid, i, ref ifData)) break;
                var devInfo = new SpDevinfoData { cbSize = Marshal.SizeOf<SpDevinfoData>() };
                SetupDiGetDeviceInterfaceDetail(set, ref ifData, IntPtr.Zero, 0, out var need, IntPtr.Zero);
                if (need == 0) continue;
                var buf = Marshal.AllocHGlobal((int)need);
                try
                {
                    Marshal.WriteInt32(buf, IntPtr.Size == 8 ? 8 : 6);
                    if (!SetupDiGetDeviceInterfaceDetail(set, ref ifData, buf, need, out _, ref devInfo)) continue;
                    var path = Marshal.PtrToStringUni(buf + 4) ?? "";
                    string? service = null;
                    var guids = new List<Guid>();
                    if (readDriver)
                    {
                        service = RegistryString(set, ref devInfo, SPDRP_SERVICE);
                        guids = InterfaceGuids(set, ref devInfo);
                    }
                    list.Add((path, service, guids));
                }
                finally { Marshal.FreeHGlobal(buf); }
            }
        }
        finally { SetupDiDestroyDeviceInfoList(set); }
        return list;
    }

    static string? RegistryString(IntPtr set, ref SpDevinfoData dev, uint prop)
    {
        var buf = new byte[512];
        if (!SetupDiGetDeviceRegistryProperty(set, ref dev, prop, out _, buf, (uint)buf.Length, out var size)) return null;
        return System.Text.Encoding.Unicode.GetString(buf, 0, (int)Math.Min(size, (uint)buf.Length)).TrimEnd('\0');
    }

    static List<Guid> InterfaceGuids(IntPtr set, ref SpDevinfoData dev)
    {
        var result = new List<Guid>();
        var key = SetupDiOpenDevRegKey(set, ref dev, DICS_FLAG_GLOBAL, 0, DIREG_DEV, KEY_READ);
        if (key == IntPtr.Zero || key == new IntPtr(-1)) return result;
        using var safe = new SafeRegistryHandle(key, true);
        using var rk = RegistryKey.FromHandle(safe);
        var values = new List<string>();
        if (rk.GetValue("DeviceInterfaceGUIDs") is string[] many) values.AddRange(many);
        if (rk.GetValue("DeviceInterfaceGUID") is string one) values.Add(one);
        foreach (var v in values) if (Guid.TryParse(v, out var g) && g != UsbDeviceInterface) result.Add(g);
        return result;
    }

    // ---- Windows ----

    const uint GENERIC_READ = 0x80000000, GENERIC_WRITE = 0x40000000, FILE_SHARE_READ = 1, FILE_SHARE_WRITE = 2, OPEN_EXISTING = 3,
        FILE_ATTRIBUTE_NORMAL = 0x80, FILE_FLAG_OVERLAPPED = 0x40000000;
    const uint DIGCF_PRESENT = 0x2, DIGCF_DEVICEINTERFACE = 0x10, SPDRP_SERVICE = 0x4, DICS_FLAG_GLOBAL = 1, DIREG_DEV = 1, KEY_READ = 0x20019;
    const uint PIPE_TRANSFER_TIMEOUT = 0x03;

    [StructLayout(LayoutKind.Sequential, Pack = 1)]
    struct SetupPacket { public byte RequestType; public byte Request; public ushort Value; public ushort Index; public ushort Length; }

    [StructLayout(LayoutKind.Sequential)]
    struct SpDeviceInterfaceData { public int cbSize; public Guid InterfaceClassGuid; public int Flags; public IntPtr Reserved; }

    [StructLayout(LayoutKind.Sequential)]
    struct SpDevinfoData { public int cbSize; public Guid ClassGuid; public int DevInst; public IntPtr Reserved; }

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern SafeFileHandle CreateFile(string name, uint access, uint share, IntPtr security, uint creation, uint flags, IntPtr template);

    [DllImport("winusb.dll", SetLastError = true)] static extern bool WinUsb_Initialize(SafeFileHandle file, out IntPtr handle);
    [DllImport("winusb.dll", SetLastError = true)] static extern bool WinUsb_Free(IntPtr handle);
    [DllImport("winusb.dll", SetLastError = true)]
    static extern bool WinUsb_ControlTransfer(IntPtr handle, SetupPacket setup, byte[] buffer, uint length, out uint transferred, IntPtr overlapped);
    [DllImport("winusb.dll", SetLastError = true)]
    static extern bool WinUsb_WritePipe(IntPtr handle, byte pipe, byte[] buffer, uint length, out uint written, IntPtr overlapped);
    [DllImport("winusb.dll", SetLastError = true)]
    static extern bool WinUsb_SetPipePolicy(IntPtr handle, byte pipe, uint policy, uint length, ref uint value);

    [DllImport("setupapi.dll", SetLastError = true)]
    static extern IntPtr SetupDiGetClassDevs(ref Guid guid, IntPtr enumerator, IntPtr parent, uint flags);
    [DllImport("setupapi.dll", SetLastError = true)]
    static extern bool SetupDiEnumDeviceInterfaces(IntPtr set, IntPtr devInfo, ref Guid guid, uint index, ref SpDeviceInterfaceData data);
    [DllImport("setupapi.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool SetupDiGetDeviceInterfaceDetail(IntPtr set, ref SpDeviceInterfaceData data, IntPtr detail, uint size, out uint required, IntPtr devInfo);
    [DllImport("setupapi.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool SetupDiGetDeviceInterfaceDetail(IntPtr set, ref SpDeviceInterfaceData data, IntPtr detail, uint size, out uint required, ref SpDevinfoData devInfo);
    [DllImport("setupapi.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool SetupDiGetDeviceRegistryProperty(IntPtr set, ref SpDevinfoData dev, uint property, out uint type, byte[] buffer, uint size, out uint required);
    [DllImport("setupapi.dll", SetLastError = true)]
    static extern IntPtr SetupDiOpenDevRegKey(IntPtr set, ref SpDevinfoData dev, uint scope, uint profile, uint keyType, uint access);
    [DllImport("setupapi.dll", SetLastError = true)] static extern bool SetupDiDestroyDeviceInfoList(IntPtr set);
}

/// <summary>NetMD recorders known to work (ids from netmd-js / Web MiniDisc).</summary>
public static class NetMdIds
{
    static readonly Dictionary<(ushort, ushort), string> Known = new()
    {
        [(0x04dd, 0x7202)] = "Sharp IM-MT899H", [(0x04dd, 0x9013)] = "Sharp IM-DR400", [(0x04dd, 0x9014)] = "Sharp IM-DR80",
        [(0x054c, 0x0034)] = "Sony PCLK-XX", [(0x054c, 0x0036)] = "Sony", [(0x054c, 0x0075)] = "Sony MZ-N1",
        [(0x054c, 0x007c)] = "Sony", [(0x054c, 0x0080)] = "Sony LAM-1", [(0x054c, 0x0081)] = "Sony MDS-JB980/NT1/JE780",
        [(0x054c, 0x0084)] = "Sony MZ-N505", [(0x054c, 0x0085)] = "Sony MZ-S1", [(0x054c, 0x0086)] = "Sony MZ-N707",
        [(0x054c, 0x008e)] = "Sony CMT-C7NT", [(0x054c, 0x0097)] = "Sony PCGA-MDN1", [(0x054c, 0x00ad)] = "Sony CMT-L7HD",
        [(0x054c, 0x00c6)] = "Sony MZ-N10", [(0x054c, 0x00c7)] = "Sony MZ-N910", [(0x054c, 0x00c8)] = "Sony MZ-N710/NF810",
        [(0x054c, 0x00c9)] = "Sony MZ-N510/N610", [(0x054c, 0x00ca)] = "Sony MZ-NE410/NF520D", [(0x054c, 0x00e7)] = "Sony CMT-M333NT/M373NT",
        [(0x054c, 0x00eb)] = "Sony MZ-NE810/NE910", [(0x054c, 0x0101)] = "Sony LAM", [(0x054c, 0x0113)] = "Aiwa AM-NX1",
        [(0x054c, 0x013f)] = "Sony MDS-S500", [(0x054c, 0x014c)] = "Aiwa AM-NX9", [(0x054c, 0x017e)] = "Sony MZ-NH1",
        [(0x054c, 0x0180)] = "Sony MZ-NH3D", [(0x054c, 0x0182)] = "Sony MZ-NH900", [(0x054c, 0x0184)] = "Sony MZ-NH700/NH800",
        [(0x054c, 0x0186)] = "Sony MZ-NH600", [(0x054c, 0x0187)] = "Sony MZ-NH600D", [(0x054c, 0x0188)] = "Sony MZ-N920",
        [(0x054c, 0x018a)] = "Sony LAM-3", [(0x054c, 0x01e9)] = "Sony MZ-DH10P", [(0x054c, 0x0219)] = "Sony MZ-RH10",
        [(0x054c, 0x021b)] = "Sony MZ-RH710/MZ-RH910", [(0x054c, 0x021d)] = "Sony CMT-AH10", [(0x054c, 0x022c)] = "Sony CMT-AH10",
        [(0x054c, 0x023c)] = "Sony DS-HMD1", [(0x054c, 0x0286)] = "Sony MZ-RH1", [(0x054c, 0x011a)] = "Sony CMT-SE7",
        [(0x054c, 0x0148)] = "Sony MDS-A1", [(0x0b28, 0x1004)] = "Kenwood MDX-J9", [(0x04da, 0x23b3)] = "Panasonic SJ-MR250",
        [(0x04da, 0x23b6)] = "Panasonic SJ-MR270", [(0x0411, 0x0083)] = "Buffalo MD-HUSB",
    };

    public static string? Find(ushort vid, ushort pid) => Known.TryGetValue((vid, pid), out var n) ? n : null;
}
