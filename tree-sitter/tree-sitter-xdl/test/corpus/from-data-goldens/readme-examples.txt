==================
webApp full
==================

webApp {
  javaVersion 17
  hotReload {
    reloadDelayMs 200
  }
}

---

(source_file
  (named_block
    name: (scope_expr
      (identifier))
    (property_assignment
      name: (identifier)
      value: (int_literal))
    (property_assignment
      name: (identifier)
      value: (anonymous_block
        (property_assignment
          name: (identifier)
          value: (int_literal))))))

==================
version catalog excerpt
==================

versionCatalog {
  versions [
    groovy: "3.0.9",
  ]
  libraries [
    acme1: "com.acme:lib:1.0",
  ]
}

---

(source_file
  (named_block
    name: (scope_expr
      (identifier))
    (property_assignment
      name: (identifier)
      value: (map_value
        (map_entry
          key: (identifier_value
            (identifier))
          value: (string_literal))))
    (property_assignment
      name: (identifier)
      value: (map_value
        (map_entry
          key: (identifier_value
            (identifier))
          value: (string_literal))))))

==================
javaLib mini
==================

javaLib {
  javaVersion 8
  dependencies {
    implementation [
      :libs.tooling,
      "com.acme:core:1.0",
    ]
  }
}

---

(source_file
  (named_block
    name: (scope_expr
      (identifier))
    (property_assignment
      name: (identifier)
      value: (int_literal))
    (property_assignment
      name: (identifier)
      value: (anonymous_block
        (property_assignment
          name: (identifier)
          value: (list_value
            (symbol_literal)
            (string_literal)))))))
