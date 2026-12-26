// Permanent public APK download (owner order 2026-12-24).
//
// The shareable link /download/bcw-tools-pro.apk must ALWAYS serve
// the latest build the owner made public (stage "all") and NEVER a
// staged Owner/Admin/Tester build. Staging overwrites apk_info_public,
// so the public link reads a separate snapshot
// (apk_info_public_download) that is written only when the owner
// makes a public-app update public from BCW Admin
// (adminSetUpdateStage, stage "all"). Staging a new testers build
// never touches the snapshot, so the public link keeps serving the
// previous public APK until the owner makes the new one public.
export const PUBLIC_DOWNLOAD_KEY = "apk_info_public_download";
export const PUBLIC_DOWNLOAD_PATH = "/download/bcw-tools-pro.apk";
export const PUBLIC_DOWNLOAD_URL =
  "https://bcw-tools-pro-api.bcw786.workers.dev" + PUBLIC_DOWNLOAD_PATH;

function validPartsInfo(info) {
  return Boolean(info && typeof info === "object" && !Array.isArray(info)
    && typeof info.partsBase === "string" && info.partsBase
    && Number(info.parts) > 0
    && Number(info.size) > 0
    && typeof info.sha256 === "string" && info.sha256);
}

/**
 * Snapshot to store for the public link, or null when this info must
 * not become the public download (staged build, Admin build, or a
 * build without immutable parts storage). Only immutable parts-based
 * builds are snapshotted: chunk storage (apk_b64_public) is mutable
 * and is overwritten by the next staged build, so pointing the
 * public link at it could leak a staged APK.
 */
export function publicDownloadSnapshot(info) {
  if (!info || info.stage === "testers") return null;
  if (!validPartsInfo(info)) return null;
  return {
    versionName: String(info.versionName || ""),
    versionCode: Number(info.versionCode) || null,
    sha256: String(info.sha256),
    size: Number(info.size),
    partsBase: String(info.partsBase),
    parts: Number(info.parts),
    partsStart: Number(info.partsStart) || 0,
    stage: "all",
    publicDownloadAt: new Date().toISOString(),
  };
}

/**
 * Which info the public link serves. The stored snapshot wins. When
 * no snapshot exists yet (first deploy), fall back to the current
 * build ONLY if it is already public (stage "all"); a staged build
 * is never served, so the link 404s instead of leaking it.
 */
export function resolvePublicDownloadInfo(snapshot, current) {
  if (validPartsInfo(snapshot) && snapshot.stage !== "testers") {
    return snapshot;
  }
  if (current && current.stage !== "testers"
      && validPartsInfo(current)) {
    return publicDownloadSnapshot(current);
  }
  return null;
}
