let double x = x * 2
let () =
  App.register "double" double;
  App.note { App.label = "plugin"; hits = 1; seen = "made by a plugin" };
  print_endline "plugin loaded"
