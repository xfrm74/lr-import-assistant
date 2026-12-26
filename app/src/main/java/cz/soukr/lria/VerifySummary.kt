package cz.soukr.lria

/**
 * Verdikt Verify backup: barva, krátký nadpis, jedna věta a co udělat teď. Zelená jen s důkazem (shoda s kartou
 * i s telefonem a nic, co by zůstalo neověřené); pořadí pravidel je od nejhoršího.
 */
data class VerifySummary(val tone: Tone, val title: String, val line: String, val next: String) {
    /** Jedním řádkem, pro seznam dávek a zkopírovanou zprávu. */
    val headline get() = "$title. $line"

    companion object {
        fun of(
            r: BatchVerifier.Report,
            /** Porovnávala se karta (jinak jen soubory v telefonu proti logu). */
            fromCard: Boolean,
            /** Dávka v telefonu vůbec není. */
            gone: Boolean = false,
            unreadable: Int = 0,
            damaged: Int = 0,
            /** Soubory, které měly jít zkontrolovat uvnitř a nešly. */
            uncheckedContent: Int = 0,
            /** Proč obsah zkontrolovaný není (zastaveno, chyba); `null` = zkontrolovaný je. */
            contentNote: String? = null,
            /** Soubory na kartě, které z ní nikdy nebyly zkopírované, a typy, které appka neumí. */
            notCopied: Int = 0,
            unsupported: Int = 0,
        ): VerifySummary {
            val counts = "${Fmt.num(r.ok)} of ${Fmt.num(r.checked)} files match."
            fun files(n: Int) = if (n == 1) "1 file" else "${Fmt.num(n)} files"
            fun s(tone: Tone, title: String, line: String, next: String) = VerifySummary(tone, title, line, next)
            val keep = "Do not erase the card."
            return when {
                r.verdict == BatchVerifier.Verdict.PROBLEMS -> s(
                    Tone.Error, "Backup has problems", "$counts $keep",
                    "Save the files again (menu, Diagnostics & tools), then verify again.",
                )
                unreadable > 0 -> s(
                    Tone.Error, "${files(unreadable)} cannot be opened", keep,
                    "Save these shots again (menu, Diagnostics & tools).",
                )
                gone -> s(
                    Tone.Warning, "Batch is not on this phone", keep,
                    "Erase the card only if you have these photos somewhere else.",
                )
                damaged > 0 -> s(
                    Tone.Warning, "Check damaged-looking files: ${Fmt.num(damaged)}", keep,
                    "Open the pictures below. If a shot is broken, save it again (menu, Diagnostics & tools).",
                )
                r.verdict == BatchVerifier.Verdict.STOPPED -> s(Tone.Info, "Check stopped", "The result is incomplete.", "Run the check again.")
                r.verdict == BatchVerifier.Verdict.INCOMPLETE -> s(
                    Tone.Warning, "Check incomplete",
                    if (r.checked == 0) "Nothing could be compared." else "Some files were not there to compare.",
                    "Keep the card and run the check again.",
                )
                notCopied > 0 -> s(
                    Tone.Warning, "Do not erase the card yet",
                    "${files(notCopied)} on it never copied" +
                        (if (unsupported > 0) ", ${Fmt.num(unsupported)} of unsupported types" else "") + ". This batch matches.",
                    "Copy the remaining files first.",
                )
                unsupported > 0 -> s(
                    Tone.Warning, "Do not erase the card yet",
                    "${files(unsupported)} on it cannot be saved by this app. This batch matches.",
                    "Copy those files another way first.",
                )
                contentNote != null -> s(Tone.Info, "File contents not checked", "$counts $contentNote", "Run the check again.")
                r.noChecksum > 0 || uncheckedContent > 0 -> s(
                    Tone.Warning, "Some files not fully checked",
                    listOfNotNull(
                        if (r.noChecksum > 0) "${files(r.noChecksum)} compared by size only." else null,
                        if (uncheckedContent > 0) "${files(uncheckedContent)} could not be checked inside." else null,
                    ).joinToString(" "),
                    "Open these files before you erase the card.",
                )
                !fromCard -> s(
                    Tone.Info, "Phone copies unchanged", "The card was not compared.",
                    "Before erasing the card, insert it and use Compare with card.",
                )
                else -> s(
                    Tone.Success, "Batch verified", "${Fmt.num(r.ok)} of ${Fmt.num(r.checked)} files match the card and the phone.",
                    "Keep the card until the photos also have a second copy (Lightroom or Raspberry Pi).",
                )
            }
        }
    }
}
