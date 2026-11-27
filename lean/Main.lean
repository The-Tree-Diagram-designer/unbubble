import LawLean

def main : IO Unit :=
  IO.println s!"law-lean pilot: hello, {LawLean.hello}! (Lean {Lean.versionString})"
