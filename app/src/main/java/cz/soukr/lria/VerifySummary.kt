package cz.soukr.lria

/**
 * Verdikt Verify backup: barva, jedna věta a co udělat dál. Zelená jen s důkazem (shoda s kartou i s telefonem a nic,
 * co by zůstalo neověřené); pořadí pravidel je od nejhoršího.
 */
data class VerifySummary(val tone: Tone, val headline: String, val next: String) {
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
            val counts = "${Fmt.num(r.ok)} of ${Fmt.num(r.checked)} checked files match."
            fun s(tone: Tone, headline: String, next: String) = VerifySummary(tone, headline, "Next: $next")
            return when {
                r.verdict == BatchVerifier.Verdict.PROBLEMS -> s(
                    Tone.Error, "Problems found. $counts",
                    "keep the card, do not erase it. Use Save all again (Diagnostics & tools), then verify again.",
                )
                unreadable > 0 -> s(
                    Tone.Error, "Cannot be opened: ${Fmt.num(unreadable)} files. $counts",
                    "keep the card until you have a good copy of these shots (Save all again).",
                )
                gone -> s(
                    Tone.Warning, "No copy of this batch on this phone. $counts",
                    "do not erase the card unless you have these photos somewhere else.",
                )
                damaged > 0 -> s(
                    Tone.Warning, "Check needed. Damaged-looking files: ${Fmt.num(damaged)}. $counts",
                    "keep the card and open the pictures below. If the shot is broken, copy it again (Save all again).",
                )
                r.verdict == BatchVerifier.Verdict.STOPPED -> s(Tone.Info, "Stopped, the result is incomplete. $counts", "run the check again.")
                r.verdict == BatchVerifier.Verdict.INCOMPLETE -> s(
                    Tone.Warning, if (r.checked == 0) "Nothing could be compared." else "Incomplete. $counts Some files were not there to compare.",
                    "keep the card and run the check again.",
                )
                notCopied > 0 || unsupported > 0 -> s(
                    Tone.Warning,
                    "This batch matches, but the card has files that were not copied: " + listOfNotNull(
                        if (notCopied > 0) "${Fmt.num(notCopied)} never copied" else null,
                        if (unsupported > 0) "${Fmt.num(unsupported)} of unsupported types" else null,
                    ).joinToString(", ") + ".",
                    "save or copy the remaining files before you erase the card.",
                )
                contentNote != null -> s(Tone.Info, "$counts $contentNote", "run the check again to check the file contents.")
                r.noChecksum > 0 || uncheckedContent > 0 -> s(
                    Tone.Warning,
                    "Check needed. $counts " + listOfNotNull(
                        if (r.noChecksum > 0) "${Fmt.num(r.noChecksum)} compared by size only." else null,
                        if (uncheckedContent > 0) "${Fmt.num(uncheckedContent)} could not be checked inside." else null,
                    ).joinToString(" "),
                    "keep the card until you have opened these files.",
                )
                !fromCard -> s(
                    Tone.Info, "Phone copies unchanged since import. The card was not compared.",
                    "before erasing the card, insert it and use Compare with card.",
                )
                else -> s(
                    Tone.Success, "OK. $counts",
                    "keep the card until the photos also have a second copy (Lightroom or Raspberry Pi).",
                )
            }
        }
    }
}
