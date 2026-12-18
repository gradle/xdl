# Changelog

## Unreleased

- In the Visual tab, a record value and an extension in the body of a preset take a preset picker,
  and a value that a referenced preset gives is edited in the body of the reference.
- Override on an inherited record writes the record as an empty block, or as the reference of the
  preset that its definition invokes, and its values stay inherited. An inherited map entry whose
  value is a record has Override too. With a server that does not plan it, such as that of an older
  Gradle distribution, the edit is refused with the server's reason.
- A value that only inherits a preset names it in its pickers, with a lock. A server that does not
  report the preset leaves the pickers as before.

## 0.1.0

Initial release.
