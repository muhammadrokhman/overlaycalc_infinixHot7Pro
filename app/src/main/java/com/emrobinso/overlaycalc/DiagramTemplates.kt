package com.emrobinso.overlaycalc

/** Prompt AI dan contoh awal tiap jenis diagram (murni, tanpa API Android). */
class DiagramTemplate(val kind: String, val prompt: String, val sample: String)

object DiagramTemplates {
    val all = listOf(
        DiagramTemplate(
            "JSON",
            "Susun data tentang [TOPIK] sebagai JSON valid bertingkat (maksimal 4 tingkat). Jawab hanya JSON, tanpa penjelasan.",
            """
            {
              "proyek": "Toko Online",
              "fitur": ["katalog", "keranjang", "bayar"],
              "tim": { "frontend": 2, "backend": 1 },
              "rilis": false
            }
            """.trimIndent()
        ),
        DiagramTemplate(
            "YAML",
            "Susun struktur tentang [TOPIK] sebagai YAML sederhana (tanpa anchor, alias, atau tag). Jawab hanya YAML, tanpa penjelasan.",
            """
            server:
              host: 0.0.0.0
              port: 8080
            layanan:
              - nama: web
                replika: 2
              - nama: db
                replika: 1
            """.trimIndent()
        ),
        DiagramTemplate(
            "gitGraph",
            "Buat alur git untuk [TOPIK] sebagai mermaid gitGraph. Hanya pakai commit, branch, checkout, merge, cherry-pick. " +
                "Label commit pendek. Jawab hanya kodenya, tanpa penjelasan.",
            """
            gitGraph
              commit id: "awal"
              branch develop
              commit id: "setup"
              branch fitur
              commit id: "form"
              commit id: "validasi"
              checkout develop
              merge fitur
              checkout main
              merge develop tag: "v1.0"
              commit id: "hotfix"
            """.trimIndent()
        ),
        DiagramTemplate(
            "stateDiagram",
            "Buat mermaid stateDiagram-v2 untuk [TOPIK]. Pakai [*] untuk awal dan akhir, beri label pendek di transisi. " +
                "Jawab hanya kodenya, tanpa penjelasan.",
            """
            stateDiagram-v2
              [*] --> Keranjang
              Keranjang --> Bayar : checkout
              state cek <<choice>>
              Bayar --> cek
              cek --> Dikirim : berhasil
              cek --> Keranjang : gagal
              state Dikirim {
                [*] --> Dikemas
                Dikemas --> Diantar : kurir ambil
              }
              Dikirim --> Selesai : diterima
              Selesai --> [*]
            """.trimIndent()
        )
    )

    /** Judul dari frontmatter mermaid (--- title: … ---), atau null. */
    fun title(source: String): String? {
        val lines = source.trimStart().lines()
        if (lines.firstOrNull()?.trim() != "---") return null
        return lines.drop(1).takeWhile { it.trim() != "---" }
            .firstOrNull { it.trim().startsWith("title:") }
            ?.substringAfter(':')?.trim()?.ifEmpty { null }
    }
}
