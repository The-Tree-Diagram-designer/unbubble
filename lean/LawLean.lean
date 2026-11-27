-- This module serves as the root of the `LawLean` library.
-- Import modules here that should be built as part of the library.
-- (LawLean/Enumerate.lean is the root of the `enumerate` executable, not part of the library.)
import LawLean.Basic
import LawLean.Facts
import LawLean.Model
import LawLean.Code
-- the theorem modules (so a plain `lake build` kernel-checks every proof)
import LawLean.Theorems.total
import LawLean.Theorems.opinion
import LawLean.Theorems.scam
import LawLean.Theorems.evidence
import LawLean.Theorems.stakes
import LawLean.Theorems.readable
import LawLean.Post
import LawLean.Theorems.multi
import LawLean.TraceIn
import LawLean.Theorems.trace
import LawLean.Doubt
import LawLean.Theorems.doubt
