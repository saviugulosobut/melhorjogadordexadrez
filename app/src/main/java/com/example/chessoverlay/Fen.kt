package com.example.chessoverlay

/** Grade 8x8 em orientação FEN: [0] = rank 8 ... [7] = rank 1; coluna 0 = arquivo a. '.' = vazio. */
object Fen {
    fun placement(g: Array<CharArray>): String = g.joinToString("/") { row ->
        buildString {
            var empty = 0
            for (ch in row) {
                if (ch == '.') empty++ else {
                    if (empty > 0) { append(empty); empty = 0 }
                    append(ch)
                }
            }
            if (empty > 0) append(empty)
        }
    }

    const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"

    /** Direitos de roque: só podem ser perdidos durante a partida (nunca recuperados). */
    class Rights {
        var wK = true; var wQ = true; var bK = true; var bQ = true
        fun reset() { wK = true; wQ = true; bK = true; bQ = true }
        fun update(g: Array<CharArray>) {
            if (g[7][4] != 'K') { wK = false; wQ = false }
            if (g[7][7] != 'R') wK = false
            if (g[7][0] != 'R') wQ = false
            if (g[0][4] != 'k') { bK = false; bQ = false }
            if (g[0][7] != 'r') bK = false
            if (g[0][0] != 'r') bQ = false
        }
        fun text(): String {
            val s = (if (wK) "K" else "") + (if (wQ) "Q" else "") + (if (bK) "k" else "") + (if (bQ) "q" else "")
            return if (s.isEmpty()) "-" else s
        }
    }

    /**
     * Casa de en passant: só se o último lance foi um avanço duplo de peão do ADVERSÁRIO de quem joga
     * (senão "-"). [whiteToMove] = de quem é a vez agora.
     */
    fun epSquare(prev: Array<CharArray>?, cur: Array<CharArray>, whiteToMove: Boolean): String {
        if (prev == null) return "-"
        for (c in 0..7) {
            if (whiteToMove) {
                if (prev[1][c] == 'p' && cur[1][c] == '.' && cur[3][c] == 'p') return "${'a' + c}6"
            } else {
                if (prev[6][c] == 'P' && cur[6][c] == '.' && cur[4][c] == 'P') return "${'a' + c}3"
            }
        }
        return "-"
    }

    fun build(
        g: Array<CharArray>, whiteToMove: Boolean,
        rights: Rights = Rights().also { it.update(g) }, ep: String = "-", fullmove: Int = 1
    ): String {
        val side = if (whiteToMove) "w" else "b"
        return "${placement(g)} $side ${rights.text()} $ep 0 $fullmove"
    }

    fun kingsOk(g: Array<CharArray>): Boolean {
        var wk = 0; var bk = 0
        for (r in 0..7) for (c in 0..7) {
            if (g[r][c] == 'K') wk++
            if (g[r][c] == 'k') bk++
        }
        return wk == 1 && bk == 1
    }

    /** Verificações de sanidade: evita mandar posição impossível (leitura errada) para o motor. */
    fun sane(g: Array<CharArray>): Boolean {
        if (!kingsOk(g)) return false
        var w = 0; var b = 0; var wp = 0; var bp = 0
        var wkr = 0; var wkc = 0; var bkr = 0; var bkc = 0
        for (r in 0..7) for (c in 0..7) {
            val p = g[r][c]
            if (p == '.') continue
            if (p.isUpperCase()) w++ else b++
            if (p == 'P') { wp++; if (r == 0 || r == 7) return false }
            if (p == 'p') { bp++; if (r == 0 || r == 7) return false }
            if (p == 'K') { wkr = r; wkc = c }
            if (p == 'k') { bkr = r; bkc = c }
        }
        if (w > 16 || b > 16 || wp > 8 || bp > 8) return false
        if (kotlin.math.abs(wkr - bkr) <= 1 && kotlin.math.abs(wkc - bkc) <= 1) return false
        return true
    }

    /** O rei da cor [white] está em xeque? */
    fun inCheck(g: Array<CharArray>, white: Boolean): Boolean {
        val king = if (white) 'K' else 'k'
        var kr = -1; var kc = -1
        for (r in 0..7) for (c in 0..7) if (g[r][c] == king) { kr = r; kc = c }
        if (kr < 0) return false

        // peças inimigas, na caixa certa (maiúsculas se o rei for preto)
        fun foe(ch: Char, t: Char): Boolean = ch == (if (white) t.lowercaseChar() else t.uppercaseChar())

        // peões: peão preto ataca para baixo, peão branco ataca para cima
        val pr = if (white) kr - 1 else kr + 1
        if (pr in 0..7) {
            for (dc in intArrayOf(-1, 1)) {
                val c = kc + dc
                if (c in 0..7 && foe(g[pr][c], 'P')) return true
            }
        }
        // cavalos
        val kn = intArrayOf(-2, -1, -2, 1, -1, -2, -1, 2, 1, -2, 1, 2, 2, -1, 2, 1)
        var i = 0
        while (i < kn.size) {
            val r = kr + kn[i]; val c = kc + kn[i + 1]
            if (r in 0..7 && c in 0..7 && foe(g[r][c], 'N')) return true
            i += 2
        }
        // rei adversário e peças de longo alcance
        for (dr in -1..1) for (dc in -1..1) {
            if (dr == 0 && dc == 0) continue
            val diagonal = dr != 0 && dc != 0
            var r = kr + dr; var c = kc + dc
            if (r in 0..7 && c in 0..7 && foe(g[r][c], 'K')) return true
            while (r in 0..7 && c in 0..7) {
                val ch = g[r][c]
                if (ch != '.') {
                    if (foe(ch, 'Q')) return true
                    if (diagonal && foe(ch, 'B')) return true
                    if (!diagonal && foe(ch, 'R')) return true
                    break
                }
                r += dr; c += dc
            }
        }
        return false
    }

    /**
     * De quem é a vez depois da mudança prev -> cur?
     * - só um lado "ganhou" peças em casas novas => esse lado acabou de jogar, a vez é do outro;
     * - os dois lados ganharam => foram 2 lances (você e o adversário), a vez é a mesma de antes;
     * - null se não deu para saber.
     */
    fun turnAfter(prev: Array<CharArray>?, cur: Array<CharArray>, prevWhiteToMove: Boolean?): Boolean? {
        if (prev == null) return null
        var wGain = false; var bGain = false
        for (r in 0..7) for (c in 0..7) {
            val p = cur[r][c]
            if (p != '.' && p != prev[r][c]) {
                if (p.isUpperCase()) wGain = true else bGain = true
            }
        }
        return when {
            wGain && !bGain -> false
            bGain && !wGain -> true
            else -> prevWhiteToMove
        }
    }
}
