import Lake
open Lake DSL

-- Lean 4 pilot: a conclusion-only model of law-program v3.33 (single claim).
-- No external dependencies (no Mathlib): core Lean only.
package "LawLean" where
  version := v!"0.1.0"
  leanOptions := #[⟨`autoImplicit, false⟩]

@[default_target]
lean_lib «LawLean» where
  -- every module imported from LawLean.lean is built

@[default_target]
lean_exe "lawlean" where
  root := `Main

-- every input of the single-claim space in the fixed order, one code per input
-- (compared byte for byte with diff/enum-js.mjs)
@[default_target]
lean_exe "enumerate" where
  root := `LawLean.Enumerate

-- posts of several claims (and trace results) read from stdin, one code per post
-- (compared with diff/post-js.mjs eval)
lean_exe "post" where
  root := `LawLean.PostMain

-- the app's doubt rule (doubt-cut-1 + decideUnsure) on answers read from stdin
-- (compared with diff/doubt-js.mjs eval)
lean_exe "doubt" where
  root := `LawLean.DoubtMain
