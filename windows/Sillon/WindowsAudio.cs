using System.Runtime.InteropServices;
using NAudio.CoreAudioApi;

namespace Sillon;

/// <summary>
/// After bit-perfect, the other apps (games, browser…) lost the sound card while Sillon held it alone, and many
/// do not come back by themselves. Telling Windows again which speaker is the default (the same one) makes every
/// app that follows the default device reconnect: their sound returns without restarting them. This is what
/// sound-switching tools do (Windows' "policy config" interface).
/// </summary>
static class WindowsAudio
{
    [ComImport, Guid("870af99c-171d-4f9e-af0d-e63df40c2bc9")]
    class PolicyConfigClient { }

    [Guid("f8679f50-850a-41cf-9c72-430f290290c8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPolicyConfig
    {
        int GetMixFormat([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr format);
        int GetDeviceFormat([MarshalAs(UnmanagedType.LPWStr)] string id, int defaultFormat, IntPtr format);
        int ResetDeviceFormat([MarshalAs(UnmanagedType.LPWStr)] string id);
        int SetDeviceFormat([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr endpointFormat, IntPtr mixFormat);
        int GetProcessingPeriod([MarshalAs(UnmanagedType.LPWStr)] string id, int defaultPeriod, IntPtr defaultP, IntPtr minP);
        int SetProcessingPeriod([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr period);
        int GetShareMode([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr mode);
        int SetShareMode([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr mode);
        int GetPropertyValue([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr key, IntPtr value);
        int SetPropertyValue([MarshalAs(UnmanagedType.LPWStr)] string id, IntPtr key, IntPtr value);
        int SetDefaultEndpoint([MarshalAs(UnmanagedType.LPWStr)] string id, int role);
        int SetEndpointVisibility([MarshalAs(UnmanagedType.LPWStr)] string id, int visible);
    }

    /// <summary>Re-announces the default speakers, a moment after the card was given back.</summary>
    public static void WakeOtherApps() => Task.Run(async () => { await Task.Delay(400); WakeNow(); });

    /// <summary>Same, right now (when Sillon closes).</summary>
    public static void WakeNow()
    {
        try
        {
            using var en = new MMDeviceEnumerator();
            var policy = (IPolicyConfig)new PolicyConfigClient();
            foreach (var role in new[] { Role.Console, Role.Multimedia, Role.Communications })
            {
                try
                {
                    var id = en.GetDefaultAudioEndpoint(DataFlow.Render, role).ID;
                    policy.SetDefaultEndpoint(id, (int)role);
                }
                catch { }
            }
        }
        catch { }
    }
}
