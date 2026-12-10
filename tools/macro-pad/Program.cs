// MacroPad — send one combo packet to the iPad from the desk.
//
// The phone can already do this, but tuning a combo means watching the game while changing
// timings; a keypress per attempt on a PC is faster than unlocking a phone each time.
//
// Wire format is the one `MacroWire.packet` builds: `MTRIG <port0based> hx,hy,bits,ms;...`,
// sent to <ipad>:9000 where `dsipadd` forwards it to `rdmfi` for replay.

using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.RegularExpressions;

namespace MacroPad;

internal static class Program
{
    [STAThread]
    private static void Main()
    {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new MainForm());
    }
}

internal sealed record Frame(int Hx, int Hy, int Bits, int Ms);

internal sealed class MainForm : Form
{
    // Tuned on the device against 三国战纪 — see `MacroStore.PRESETS` for the notes.
    private static readonly (string Name, string Seq)[] Presets =
    {
        ("普攻 3 段", "A|@8|·|@8|A|@8|·|@8|A|@8|·|@8"),
        ("上挑", "6+A|@8|·|@8|A|@8|·|@8"),
        ("跳攻", "B|@8|·|@8|A|@8|·|@8"),
        ("下蹲攻击", "2+B|@8|·|@8|A|@8|·|@8"),
        ("冲刺 66A", "6|@2|·|@2|6|@2|·|@2|A|@8|·|@8"),
        ("反向冲刺 44A", "4|@2|·|@2|4|@2|·|@2|A|@8|·|@8"),
    };

    private readonly TextBox _ip = new() { Width = 130, Text = IpadAddress() };
    private readonly NumericUpDown _port = new() { Minimum = 1, Maximum = 65535, Value = 9000, Width = 68 };
    private readonly NumericUpDown _pad = new() { Minimum = 1, Maximum = 4, Value = 1, Width = 46 };
    private readonly TextBox _seq = new() { Width = 586, Text = Pretty(Presets[0].Seq) };
    private readonly TextBox _log = new()
    {
        Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Vertical,
        Font = new Font("Consolas", 9f), Width = 640, Height = 190,
    };

    public MainForm()
    {
        Text = "DSiPad 连招发送";
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        KeyPreview = true;

        Controls.Add(new Label
        {
            Text = "DSiPad 连招", AutoSize = true, Location = new Point(14, 12),
            Font = new Font("Segoe UI", 12f, FontStyle.Bold),
        });

        Row(14, 48, ("iPad", _ip), ("端口", _port), ("位号", _pad));

        Controls.Add(new Label { Text = "序列", AutoSize = true, Location = new Point(14, 82) });
        _seq.Location = new Point(60, 79);
        Controls.Add(_seq);

        Controls.Add(Button("发送 (F1)", 14, 112, 84, () => Fire()));
        Controls.Add(Button("清日志", 106, 112, 72, () => _log.Clear()));

        var y = 148;
        foreach (var (name, seq) in Presets)
        {
            var button = Button(name, 14, y, 170, () => { _seq.Text = Pretty(seq); Fire(seq); });
            button.TextAlign = ContentAlignment.MiddleLeft;
            Controls.Add(button);
            y += 30;
        }

        _log.Location = new Point(14, y + 4);
        Controls.Add(_log);
        ClientSize = new Size(660, y + _log.Height + 20);

        KeyDown += (_, e) =>
        {
            if (e.KeyCode == Keys.F1) Fire();
        };

        Say("序列写法与手机映射页显示的一模一样：`A|@8` 是按住 9 帧（153 毫秒）、`·|@8` 是松 9 帧、`8+A` 是方向加键。");
        Say("发送时按序列自己的节奏走，同一状态的连续帧合并成一段再发。");

        /* Self-check: the box shows `Pretty`, the buttons send the raw string. If the two disagree
           the tool would send something other than what it displays — a digit off in the direction
           table did exactly that once, and it looked like stale data rather than a bug. */
        foreach (var (name, seq) in Presets)
        {
            if (!Same(Parse(seq), Parse(Pretty(seq))))
                Say($"自检失败：{name} 显示串与源串不等价 → {Pretty(seq)}");
        }
    }

    // ---- layout ---------------------------------------------------------

    private static Button Button(string text, int x, int y, int w, Action onClick)
    {
        var b = new Button { Text = text, Location = new Point(x, y), Width = w, Height = 26 };
        b.Click += (_, _) => onClick();
        return b;
    }

    private void Row(int x, int y, (string Label, Control? Box) a, (string Label, Control? Box) b, (string Label, Control? Box) c)
    {
        var cursor = x;
        foreach (var (label, box) in new[] { a, b, c })
        {
            Controls.Add(new Label { Text = label, AutoSize = true, Location = new Point(cursor, y + 4) });
            cursor += TextRenderer.MeasureText(label, Font).Width + 6;
            if (box == null) continue;
            box.Location = new Point(cursor, y);
            Controls.Add(box);
            cursor += box.Width + 14;
        }
    }

    // ---- sending -------------------------------------------------------

    /// <summary>Send one sequence. A preset passes its own string, never the box text: `Pretty`
    /// only renders, and a rendering that is one digit off would change what gets sent.</summary>
    private void Fire(string? src = null)
    {
        var frames = Merge(Parse(src ?? _seq.Text));
        if (frames.Count == 0)
        {
            Say("序列解析出 0 帧，什么都没发");
            return;
        }
        var payload = BuildPacket((int)_pad.Value - 1, frames);
        var bytes = Encoding.ASCII.GetBytes(payload);
        try
        {
            using var udp = new UdpClient();
            udp.Send(bytes, bytes.Length, _ip.Text.Trim(), (int)_port.Value);
            Say($"{DateTime.Now:HH:mm:ss} 发送 {bytes.Length}B / {frames.Count} 段 → {_ip.Text.Trim()}:{_port.Value} P{_pad.Value}");
        }
        catch (Exception ex)
        {
            Say($"{DateTime.Now:HH:mm:ss} 发送失败：{ex.Message}");
        }
    }

    private static string BuildPacket(int port, List<Frame> frames)
    {
        var sb = new StringBuilder("MTRIG ").Append(port).Append(' ');
        for (var i = 0; i < frames.Count; i++)
        {
            if (i > 0) sb.Append(';');
            var f = frames[i];
            sb.Append(f.Hx).Append(',').Append(f.Hy).Append(',')
              .Append(f.Bits.ToString("x")).Append(',').Append(f.Ms);
        }
        return sb.ToString();
    }

    // ---- sequence parsing ----------------------------------------------

    /// <summary>Same notation as `MacroStore.parse` on the phone: `|` separates cells, `·` is a
    /// released cell, `@n` repeats the previous cell n more times, and a cell is directions
    /// (numpad 1-9) plus buttons (A B C D) joined by `+`.</summary>
    private static List<Frame> Parse(string seq)
    {
        var frames = new List<Frame>();
        var body = seq.Trim().Trim('|');
        if (body.Length == 0) return frames;
        int hx = 0, hy = 0, bits = 0;
        foreach (var raw in body.Split('|'))
        {
            var t = raw.Trim();
            if (t.Length == 0)
            {
                frames.Add(new Frame(hx, hy, bits, 17));
                continue;
            }
            if (t is "·" or "." or "-")
            {
                hx = hy = 0;
                bits = 0;
                frames.Add(new Frame(0, 0, 0, 17));
                continue;
            }
            if (t[0] == '@')
            {
                var n = Math.Clamp(Num(t[1..], 1), 1, 64);
                for (var i = 0; i < n; i++) frames.Add(new Frame(hx, hy, bits, 17));
                continue;
            }
            var rep = 0;
            var at = t.IndexOf('@');
            if (at > 0)
            {
                rep = Math.Clamp(Num(t[(at + 1)..], 0), 0, 64);
                t = t[..at];
            }
            if (!Cell(t, out hx, out hy, out bits)) continue;
            frames.Add(new Frame(hx, hy, bits, 17));
            for (var i = 0; i < rep; i++) frames.Add(new Frame(hx, hy, bits, 17));
        }
        return frames;
    }

    private static bool Cell(string t, out int hx, out int hy, out int bits)
    {
        hx = hy = bits = 0;
        foreach (var a in t.Split('+'))
        {
            switch (a)
            {
                case "A": bits |= 1 << 0; continue;
                case "B": bits |= 1 << 1; continue;
                case "C": bits |= 1 << 2; continue;
                case "D": bits |= 1 << 3; continue;
                case "1": hx = -1; hy = 1; continue;
                case "2": hx = 0; hy = 1; continue;
                case "3": hx = 1; hy = 1; continue;
                case "4": hx = -1; hy = 0; continue;
                case "6": hx = 1; hy = 0; continue;
                case "7": hx = -1; hy = -1; continue;
                case "8": hx = 0; hy = -1; continue;
                case "9": hx = 1; hy = -1; continue;
            }
        }
        return hx != 0 || hy != 0 || bits != 0;
    }

    private static int Num(string s, int dft) =>
        int.TryParse(s.Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out var v) ? v : dft;

    /// <summary>One cell printed the way the phone prints it: direction first (numpad 1-9), then the
    /// face buttons in bit order, joined by `+`; a released cell prints as nothing.</summary>
    private static string CellText(Frame f)
    {
        var sb = new StringBuilder(8);
        if (f.Hx != 0 || f.Hy != 0)
        {
            if (f.Hx == 0) sb.Append(f.Hy < 0 ? '8' : '2');
            else if (f.Hy == 0) sb.Append(f.Hx < 0 ? '4' : '6');
            else if (f.Hx < 0) sb.Append(f.Hy < 0 ? '7' : '1');
            else sb.Append(f.Hy < 0 ? '9' : '3');
        }
        string[] names = { "A", "B", "C", "D", "L1", "R1", "L2", "R2", "L3", "R3", "ST", "SE" };
        for (var i = 0; i < names.Length; i++)
        {
            if ((f.Bits & (1 << i)) == 0) continue;
            if (sb.Length > 0) sb.Append('+');
            sb.Append(names[i]);
        }
        return sb.ToString();
    }

    /// <summary>Frame-by-frame rendering with identical neighbours folded into `|@n`, the same text
    /// `MacroStore.pretty` shows on the phone's mapping page. Long combos stop at 72 characters —
    /// a reader needs to recognise the shape, not audit every frame.</summary>
    private static string Pretty(string seq)
    {
        if (!seq.Contains('|')) return Regex.Replace(seq, "@\\d+", "").Trim();
        var frames = Parse(seq);
        var sb = new StringBuilder();
        var i = 0;
        while (i < frames.Count)
        {
            var a = frames[i];
            var j = i + 1;
            while (j < frames.Count && frames[j].Hx == a.Hx && frames[j].Hy == a.Hy && frames[j].Bits == a.Bits) j++;
            var run = j - i;
            if (sb.Length > 0) sb.Append('|');
            var cell = CellText(a);
            sb.Append(cell.Length == 0 ? "·" : cell);
            if (run > 1) sb.Append("|@").Append(run - 1);
            i = j;
            if (sb.Length > 72)
            {
                sb.Append('…');
                break;
            }
        }
        return sb.ToString();
    }

    /// <summary>Fold identical neighbours into one segment with the summed duration. Lossless on the
    /// wire, and it keeps a long combo far away from the receiver's packet buffer: 54 frames of
    /// `0,0,1,17;` is over 500 bytes, the same combo as 6 runs is 60.</summary>
    private static List<Frame> Merge(List<Frame> frames)
    {
        var runs = new List<Frame>();
        foreach (var f in frames)
        {
            if (runs.Count > 0 && runs[^1].Hx == f.Hx && runs[^1].Hy == f.Hy && runs[^1].Bits == f.Bits)
                runs[^1] = runs[^1] with { Ms = runs[^1].Ms + f.Ms };
            else
                runs.Add(f);
        }
        return runs;
    }

    private static bool Same(List<Frame> a, List<Frame> b)
    {
        if (a.Count != b.Count) return false;
        for (var i = 0; i < a.Count; i++)
            if (a[i] != b[i]) return false;
        return true;
    }

    private void Say(string line) => _log.AppendText(line + Environment.NewLine);

    /// <summary>The iPad address lives in `AGENTS.local.md` (gitignored), never in this source.
    /// Walk up from the binary until that file turns up; an empty box is better than a stale IP.</summary>
    private static string IpadAddress()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        for (var i = 0; i < 8 && dir != null; i++, dir = dir.Parent)
        {
            var doc = Path.Combine(dir.FullName, "AGENTS.local.md");
            if (!File.Exists(doc)) continue;
            var text = File.ReadAllText(doc);
            var block = Regex.Match(text, @"```ini\s*\n(.*?)```", RegexOptions.Singleline);
            var scope = block.Success ? block.Groups[1].Value : text;
            var ip = Regex.Match(scope, @"^\s*ipad\.ip\s*=\s*(\S+)", RegexOptions.Multiline);
            if (ip.Success) return ip.Groups[1].Value.Trim('"', '\'');
        }
        return "";
    }
}