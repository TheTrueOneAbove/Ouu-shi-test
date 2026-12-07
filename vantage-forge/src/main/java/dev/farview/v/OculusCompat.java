package dev.farview.v;

import net.irisshaders.iris.api.v0.IrisApi;

/** Talks to Oculus (or Iris). Only loaded when one of them is installed. */
final class OculusCompat {
	private OculusCompat() {}

	/** True while a shader pack is drawing its shadow map: LODs are not drawn into it. */
	static boolean shadowPass() {
		try {
			return IrisApi.getInstance().isRenderingShadowPass();
		} catch (Throwable t) {
			return false;
		}
	}

	static boolean packInUse() {
		try {
			return IrisApi.getInstance().isShaderPackInUse();
		} catch (Throwable t) {
			return false;
		}
	}
}
