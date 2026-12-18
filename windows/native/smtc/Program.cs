using System.Globalization;
using System.Text;
using System.Text.Json;
using Windows.Media;
using Windows.Storage;
using Windows.Storage.Streams;

internal static class Program
{
    private static SystemMediaTransportControls? controls;
    private static readonly object OutputLock = new();

    [STAThread]
    private static async Task<int> Main(string[] args)
    {
        if (args.Length != 1 || !long.TryParse(args[0], NumberStyles.Integer, CultureInfo.InvariantCulture, out var hwndValue))
        {
            WriteEvent("error|invalid-window-handle");
            return 2;
        }

        try
        {
            var hwnd = new IntPtr(hwndValue);
            controls = SystemMediaTransportControlsInterop.GetForWindow(hwnd);
            controls.IsEnabled = true;
            controls.IsPlayEnabled = true;
            controls.IsPauseEnabled = true;
            controls.IsNextEnabled = true;
            controls.IsPreviousEnabled = true;
            controls.IsStopEnabled = true;
            controls.ButtonPressed += OnButtonPressed;
            controls.PlaybackPositionChangeRequested += OnPositionChangeRequested;
            controls.ShuffleEnabledChangeRequested += OnShuffleEnabledChangeRequested;
            controls.AutoRepeatModeChangeRequested += OnAutoRepeatModeChangeRequested;
            controls.PlaybackStatus = MediaPlaybackStatus.Stopped;
            WriteEvent("ready");

            string? line;
            while ((line = await Console.In.ReadLineAsync()) != null)
            {
                if (line.Length > 64 * 1024) continue;
                if (line.Equals("quit", StringComparison.OrdinalIgnoreCase)) break;
                try
                {
                    using var document = JsonDocument.Parse(line);
                    var root = document.RootElement;
                    var title = ReadString(root, "title") ?? "Quantune";
                    var artist = ReadString(root, "artist") ?? "";
                    var album = ReadString(root, "album") ?? "";
                    var thumbnail = ReadString(root, "thumbnailPath");
                    var durationMs = ReadLong(root, "durationMs");
                    var positionMs = ReadLong(root, "positionMs");
                    var isPlaying = root.TryGetProperty("isPlaying", out var playingElement) &&
                        playingElement.ValueKind == JsonValueKind.True;
                    var shuffle = ReadBoolean(root, "shuffle");
                    var repeatOne = ReadBoolean(root, "repeatOne");
                    var sessionButtons = ReadStringSet(root, "sessionButtons");
                    controls.IsRewindEnabled = sessionButtons.Contains("back10");
                    controls.IsFastForwardEnabled = sessionButtons.Contains("ahead30");
                    controls.ShuffleEnabled = sessionButtons.Contains("shuffle") && shuffle;
                    controls.AutoRepeatMode = sessionButtons.Contains("repeat") && repeatOne
                        ? MediaPlaybackAutoRepeatMode.Track
                        : MediaPlaybackAutoRepeatMode.None;

                    var display = controls.DisplayUpdater;
                    display.ClearAll();
                    display.Type = MediaPlaybackType.Music;
                    display.MusicProperties.Title = title;
                    display.MusicProperties.Artist = artist;
                    display.MusicProperties.AlbumTitle = album;

                    if (!string.IsNullOrWhiteSpace(thumbnail) && File.Exists(thumbnail))
                    {
                        try
                        {
                            var storageFile = await StorageFile.GetFileFromPathAsync(thumbnail);
                            display.Thumbnail = RandomAccessStreamReference.CreateFromFile(storageFile);
                        }
                        catch { }
                    }

                    display.Update();
                    controls.PlaybackStatus = isPlaying
                        ? MediaPlaybackStatus.Playing
                        : (durationMs > 0 ? MediaPlaybackStatus.Paused : MediaPlaybackStatus.Stopped);

                    var timeline = new SystemMediaTransportControlsTimelineProperties
                    {
                        StartTime = TimeSpan.Zero,
                        EndTime = TimeSpan.FromMilliseconds(Math.Max(0, durationMs)),
                        Position = TimeSpan.FromMilliseconds(Math.Clamp(positionMs, 0, Math.Max(0, durationMs))),
                        MinSeekTime = TimeSpan.Zero,
                        MaxSeekTime = TimeSpan.FromMilliseconds(Math.Max(0, durationMs))
                    };
                    controls.UpdateTimelineProperties(timeline);
                }
                catch (Exception ex)
                {
                    WriteEvent("error|" + Sanitize(ex.Message));
                }
            }
        }
        catch (Exception ex)
        {
            WriteEvent("error|" + Sanitize(ex.Message));
            return 1;
        }
        finally
        {
            if (controls != null)
            {
                controls.ButtonPressed -= OnButtonPressed;
                controls.PlaybackPositionChangeRequested -= OnPositionChangeRequested;
                controls.ShuffleEnabledChangeRequested -= OnShuffleEnabledChangeRequested;
                controls.AutoRepeatModeChangeRequested -= OnAutoRepeatModeChangeRequested;
                controls.PlaybackStatus = MediaPlaybackStatus.Stopped;
                controls.DisplayUpdater.ClearAll();
                controls.DisplayUpdater.Update();
            }
        }
        return 0;
    }

    private static void OnButtonPressed(SystemMediaTransportControls sender, SystemMediaTransportControlsButtonPressedEventArgs args)
    {
        var name = args.Button switch
        {
            SystemMediaTransportControlsButton.Play => "play",
            SystemMediaTransportControlsButton.Pause => "pause",
            SystemMediaTransportControlsButton.Next => "next",
            SystemMediaTransportControlsButton.Previous => "previous",
            SystemMediaTransportControlsButton.Stop => "stop",
            SystemMediaTransportControlsButton.Rewind => "back10",
            SystemMediaTransportControlsButton.FastForward => "ahead30",
            _ => "unknown"
        };
        WriteEvent("button|" + name);
    }

    private static void OnPositionChangeRequested(
        SystemMediaTransportControls sender,
        PlaybackPositionChangeRequestedEventArgs args)
    {
        WriteEvent("seek|" + args.RequestedPlaybackPosition.TotalMilliseconds.ToString("0", CultureInfo.InvariantCulture));
    }

    private static void OnShuffleEnabledChangeRequested(
        SystemMediaTransportControls sender,
        ShuffleEnabledChangeRequestedEventArgs args)
    {
        WriteEvent("shuffle|" + args.RequestedShuffleEnabled.ToString().ToLowerInvariant());
    }

    private static void OnAutoRepeatModeChangeRequested(
        SystemMediaTransportControls sender,
        AutoRepeatModeChangeRequestedEventArgs args)
    {
        WriteEvent("repeat|" + args.RequestedAutoRepeatMode.ToString());
    }

    private static bool ReadBoolean(JsonElement root, string key) =>
        root.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.True;

    private static HashSet<string> ReadStringSet(JsonElement root, string key)
    {
        var result = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        if (!root.TryGetProperty(key, out var value) || value.ValueKind != JsonValueKind.Array) return result;
        foreach (var item in value.EnumerateArray())
        {
            if (item.ValueKind == JsonValueKind.String)
            {
                var text = item.GetString();
                if (!string.IsNullOrWhiteSpace(text)) result.Add(text);
            }
        }
        return result;
    }

    private static string? ReadString(JsonElement root, string key) =>
        root.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString()
            : null;

    private static long ReadLong(JsonElement root, string key) =>
        root.TryGetProperty(key, out var value) && value.TryGetInt64(out var number)
            ? number
            : 0;

    private static void WriteEvent(string value)
    {
        lock (OutputLock)
        {
            Console.WriteLine(value);
            Console.Out.Flush();
        }
    }

    private static string Sanitize(string value) =>
        value.Replace("\r", " ").Replace("\n", " ").Replace("|", "/").Take(300).Aggregate(
            new StringBuilder(),
            (builder, ch) => builder.Append(ch)
        ).ToString();
}
