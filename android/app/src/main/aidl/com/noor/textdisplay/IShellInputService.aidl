package com.noor.textdisplay;

interface IShellInputService {
    void destroy() = 16777114;
    boolean injectSwipe(int x1, int y1, int x2, int y2, int durationMs) = 1;
    boolean injectTap(int x, int y) = 2;
    int getUid() = 3;
}
