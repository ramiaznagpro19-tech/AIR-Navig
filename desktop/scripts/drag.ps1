param([int]$x1, [int]$y1, [int]$x2, [int]$y2)
Add-Type @"
using System.Runtime.InteropServices;
public class M {
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern void mouse_event(uint f, int x, int y, uint d, int e);
}
"@
[M]::SetCursorPos($x1, $y1); Start-Sleep -Milliseconds 300
[M]::mouse_event(2, 0, 0, 0, 0); Start-Sleep -Milliseconds 300
for ($i = 1; $i -le 10; $i++) { [M]::SetCursorPos($x1 + ($x2 - $x1) * $i / 10, $y1 + ($y2 - $y1) * $i / 10); Start-Sleep -Milliseconds 40 }
Start-Sleep -Milliseconds 200
[M]::mouse_event(4, 0, 0, 0, 0); Start-Sleep -Milliseconds 300
