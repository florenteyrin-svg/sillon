using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Shell;
using static Sillon.Ui;

namespace Sillon;

/// <summary>
/// The top of the window in the colours of the theme, with its minimise, maximise and close buttons, in place of
/// Windows' own bar. The rest of it moves the window; a double click maximises it, like everywhere.
/// </summary>
public sealed class TitleBar : Grid
{
    public const double Bar = 34;
    readonly Window window;
    readonly TextBlock[] icons;

    public TitleBar(Window window, Brush ink)
    {
        this.window = window;
        VerticalAlignment = VerticalAlignment.Top;
        Height = Bar;
        var sp = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        icons = [Icon("\uE921", 10, ink), Icon("\uE922", 10, ink), Icon("\uE8BB", 10, ink)];
        sp.Children.Add(Button(icons[0], "Réduire", () => SystemCommands.MinimizeWindow(window)));
        sp.Children.Add(Button(icons[1], "Agrandir", () =>
        {
            if (window.WindowState == WindowState.Maximized) SystemCommands.RestoreWindow(window); else SystemCommands.MaximizeWindow(window);
        }));
        sp.Children.Add(Button(icons[2], "Fermer", () => SystemCommands.CloseWindow(window), close: true));
        Children.Add(sp);
        Refresh();
    }

    /// <summary>The middle icon follows the state of the window.</summary>
    public void Refresh() => icons[1].Text = window.WindowState == WindowState.Maximized ? "\uE923" : "\uE922";

    public Brush Ink { set { foreach (var i in icons) i.Foreground = value; } }

    static Border Button(TextBlock icon, string tip, Action click, bool close = false)
    {
        icon.HorizontalAlignment = HorizontalAlignment.Center;
        icon.VerticalAlignment = VerticalAlignment.Center;
        var b = new Border { Width = 46, Height = Bar, Background = Brushes.Transparent, Child = icon, ToolTip = tip };
        WindowChrome.SetIsHitTestVisibleInChrome(b, true);
        Brush? own = null;
        b.MouseEnter += (_, _) =>
        {
            b.Background = close ? Hex("#E81123") : Hex("#30808080");
            if (close) { own = icon.Foreground; icon.Foreground = Brushes.White; }
        };
        b.MouseLeave += (_, _) =>
        {
            b.Background = Brushes.Transparent;
            if (own != null) { icon.Foreground = own; own = null; }
        };
        b.MouseLeftButtonUp += (_, e) => { e.Handled = true; click(); };
        return b;
    }

    // ---- the window around it ----

    /// <summary>Takes Windows' own bar away, or gives it back (full screen).</summary>
    public static void Attach(Window w, bool on) =>
        WindowChrome.SetWindowChrome(w, on
            ? new WindowChrome { CaptionHeight = Bar, ResizeBorderThickness = new Thickness(6), GlassFrameThickness = new Thickness(0, 0, 0, 1), CornerRadius = new CornerRadius(0), UseAeroCaptionButtons = false }
            : null);

    /// <summary>A maximised window without bar goes a little over the edges of the screen: how much, on each side.</summary>
    public static Thickness Overflow(Window w)
    {
        if (w.WindowState != WindowState.Maximized || w.WindowStyle == WindowStyle.None) return new Thickness(0);
        var h = new WindowInteropHelper(w).Handle;
        var info = new MonitorInfo { Size = Marshal.SizeOf<MonitorInfo>() };
        if (h == IntPtr.Zero || !GetWindowRect(h, out var r) || !GetMonitorInfo(MonitorFromWindow(h, 2), ref info)) return new Thickness(0);
        var dpi = VisualTreeHelper.GetDpi(w);
        double X(int px) => Math.Clamp(px, 0, 40) / dpi.DpiScaleX;
        double Y(int px) => Math.Clamp(px, 0, 40) / dpi.DpiScaleY;
        return new Thickness(X(info.Work.Left - r.Left), Y(info.Work.Top - r.Top), X(r.Right - info.Work.Right), Y(r.Bottom - info.Work.Bottom));
    }

    /// <summary>The other windows keep Windows' bar, in their own colour instead of white (Windows 11; dark on Windows 10).</summary>
    public static void Colour(Window w, Brush back)
    {
        void Go()
        {
            if (back is not SolidColorBrush { Color: var c }) return;
            var h = new WindowInteropHelper(w).Handle;
            var dark = 0.299 * c.R + 0.587 * c.G + 0.114 * c.B < 128 ? 1 : 0;
            var ink = dark == 1 ? 0xFFFFFF : 0x000000;
            var colour = c.R | c.G << 8 | c.B << 16;
            try
            {
                // An older Windows answers with an error code and keeps its bar
                DwmSetWindowAttribute(h, 20, ref dark, 4);   // dark bar
                DwmSetWindowAttribute(h, 34, ref colour, 4); // thin border
                DwmSetWindowAttribute(h, 35, ref colour, 4); // bar
                DwmSetWindowAttribute(h, 36, ref ink, 4);    // its words
                var round = 2;
                DwmSetWindowAttribute(h, 33, ref round, 4);  // round corners
            }
            catch (Exception e) when (e is DllNotFoundException or EntryPointNotFoundException) { }
        }
        if (new WindowInteropHelper(w).Handle != IntPtr.Zero) Go(); else w.SourceInitialized += (_, _) => Go();
    }

    [StructLayout(LayoutKind.Sequential)] struct Rect4 { public int Left, Top, Right, Bottom; }
    [StructLayout(LayoutKind.Sequential)] struct MonitorInfo { public int Size; public Rect4 Monitor, Work; public int Flags; }
    [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out Rect4 r);
    [DllImport("user32.dll")] static extern IntPtr MonitorFromWindow(IntPtr h, uint flags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern bool GetMonitorInfo(IntPtr m, ref MonitorInfo i);
    [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr h, int attribute, ref int value, int size);
}
