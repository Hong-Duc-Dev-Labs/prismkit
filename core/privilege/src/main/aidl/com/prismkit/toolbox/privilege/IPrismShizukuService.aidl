package com.prismkit.toolbox.privilege;

import android.os.Bundle;

interface IPrismShizukuService {
    void destroy() = 16777114;
    Bundle execCommand(in String[] argv) = 1;
    Bundle readFile(String path) = 2;
    Bundle writeFileAtomic(String path, in byte[] content, String modeOctal) = 3;
    Bundle sampleSystemMetrics(String surfaceLayerHint) = 4;
}
