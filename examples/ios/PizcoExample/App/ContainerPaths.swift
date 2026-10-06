import Foundation

/// Resolves a model path handed to the app from outside.
///
/// `xcrun devicectl device copy to` puts a file into the app's data container without telling the
/// host what the container's absolute path is, so `device.sh` can only name the file — `Documents`
/// relative. An absolute path is taken as it is; anything else is resolved against the app's own
/// documents directory, which is where `copy to --domain-type appDataContainer` lands it.
func resolveContainerPath(_ path: String) -> String {
  if path.hasPrefix("/") { return path }
  let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
  return documents.appendingPathComponent(path).path
}
