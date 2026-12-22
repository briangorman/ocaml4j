(* The calculator window: the scene graph is built here with typed bindings to JavaFX, and
   every event handler is an OCaml closure over a Calc.Session. Must run on the JavaFX
   application thread (see Fx). *)

module Session = Calc.Session
module Scene = Javafx.Scene.Scene
module Pane = Javafx.Scene.Layout.Pane
module JString = Java.Lang.String
module Base64 = Java.Util.Base64
module Encoder = Java.Util.Base64.Encoder
module Button = Javafx.Scene.Control.Button
module Label = Javafx.Scene.Control.Label
module ListView = Javafx.Scene.Control.ListView
module Grid = Javafx.Scene.Layout.GridPane
module VBox = Javafx.Scene.Layout.VBox
module HBox = Javafx.Scene.Layout.HBox
module BorderPane = Javafx.Scene.Layout.BorderPane
module Priority = Javafx.Scene.Layout.Priority
module EventHandler = Javafx.Event.EventHandler
module KeyEvent = Javafx.Scene.Input.KeyEvent
module SelectionModel = Javafx.Scene.Control.MultipleSelectionModel
module ObservableList = Javafx.Collections.ObservableList

type t = {
  session : Session.t;
  stage : Javafx.Stage.Stage.t;
  scene : Javafx.Scene.Scene.t;
  display : Label.t;
  status : Label.t;
  memory : Label.t;
  angle : Button.t;
  history : Jtypes.java_lang_String ListView.t;
  buttons : (string * Button.t) list;  (** by caption *)
}

(* Any node as a Node, for lists of mixed nodes (a coercion [:>] needs the exact source type). *)
let node = Javafx.Scene.Node.upcast

let add_all parent nodes =
  let children = parent#!Pane.getChildren () in
  ignore (children#!addAll_Object_array nodes)

(* Keypad: caption, key, CSS class. The engine accepts the same symbols as typed text. *)
let functions =
  let f name = name, Session.Insert (name ^ "("), "fn" in
  [ [ "DEG", Session.Toggle_angle, "mode"; "MC", Mem_clear, "mem"; "MR", Mem_recall, "mem";
      "M+", Mem_plus, "mem"; "M\u{2212}", Mem_minus, "mem" ];
    [ f "sin"; f "cos"; f "tan"; "\u{03C0}", Insert "\u{03C0}", "fn"; "e", Insert "e", "fn" ];
    [ f "asin"; f "acos"; f "atan"; "(", Insert "(", "fn"; ")", Insert ")", "fn" ];
    [ f "ln"; f "log"; f "exp"; "x\u{00B2}", Insert "^2", "fn"; "x\u{02B8}", Insert "^", "fn" ];
    [ "\u{221A}", Insert "\u{221A}(", "fn"; f "abs"; "n!", Insert "!", "fn"; "10\u{02E3}", Insert "10^", "fn";
      "1/x", Insert "^-1", "fn" ] ]

let keypad =
  let d s = s, Session.Insert s, "digit" and o s = s, Session.Insert s, "op" in
  [ [ "C", Session.Clear, "clear"; "\u{232B}", Backspace, "clear"; "%", Insert "%", "op";  (* modulo *) o "\u{00F7}" ];
    [ d "7"; d "8"; d "9"; o "\u{00D7}" ];
    [ d "4"; d "5"; d "6"; o "\u{2212}" ];
    [ d "1"; d "2"; d "3"; o "+" ];
    [ d "0"; d "."; "ans", Ans, "op"; "=", Equals, "equals" ] ]

let css = {|
.root { -fx-background-color: #1e1f24; -fx-font-family: "DejaVu Sans", sans-serif; }
.display-box { -fx-background-color: #2b2d35; -fx-background-radius: 6; -fx-padding: 8 12 8 12; }
.display { -fx-text-fill: #f4f4f4; -fx-font-size: 30px; }
.status { -fx-text-fill: #ff7a7a; -fx-font-size: 12px; }
.indicator { -fx-text-fill: #9fb3ff; -fx-font-size: 12px; }
.button { -fx-font-size: 15px; -fx-text-fill: #f4f4f4; -fx-background-radius: 5;
          -fx-background-color: #3a3d48; -fx-pref-width: 64; -fx-pref-height: 44; }
.button:hover { -fx-background-color: #4a4e5c; }
.button:pressed { -fx-background-color: #5b6070; }
.fn { -fx-background-color: #31343e; -fx-font-size: 13px; }
.mem, .mode { -fx-background-color: #2a3a4f; -fx-font-size: 13px; }
.op { -fx-background-color: #4b4f60; }
.clear { -fx-background-color: #6b3b3b; }
.equals { -fx-background-color: #3f6fd8; }
.history-title { -fx-text-fill: #c8c8c8; -fx-font-size: 13px; }
.list-view { -fx-background-color: #2b2d35; -fx-pref-width: 220; }
.list-cell { -fx-background-color: #2b2d35; -fx-text-fill: #e0e0e0; }
.list-cell:filled:selected { -fx-background-color: #3f6fd8; }
|}

(* Writes the session's state into the controls. *)
let refresh ui =
  let s = ui.session in
  ui.display#!Label.setText (Session.display s);
  ui.status#!Label.setText (Session.status s);
  ui.memory#!Label.setText (Session.memory_label s);
  ui.angle#!Button.setText (Session.angle_label s);
  let items =
    List.map (fun (e : Session.entry) ->
      [%jvm JString.create ((e.expr ^ "  =  " ^ e.result) : string)]) (Session.history s) in
  let history = ui.history#!ListView.getItems () in
  ignore (history#!setAll_Object_array items)

let press ui key =
  Session.press ui.session key;
  refresh ui

let grid rows build =
  let g = [%jvm Grid.create ()] in
  g#!setHgap 6.0;
  g#!setVgap 6.0;
  List.iteri (fun r row ->
    List.iteri (fun c cell -> g#!add (node (build cell)) c r) row) rows;
  g

let create (stage : Javafx.Stage.Stage.t) : t =
  let session = Session.create () in
  let label cls =
    let l = [%jvm Label.create ()] in
    ignore ((l#!getStyleClass ())#!add [%jvm JString.create (cls : string)]);
    l
  in
  let display = label "display" and status = label "status" and memory = label "indicator" in
  let history = [%jvm ListView.create ()] in
  let ui_ref = ref None in
  let on_key key = match !ui_ref with Some ui -> press ui key | None -> () in
  let buttons = ref [] in
  let button (caption, key, cls) =
    let b = [%jvm Button.create (caption : string)] in
    ignore ((b#!getStyleClass ())#!add [%jvm JString.create (cls : string)]);
    (* keyboard input goes to the scene; buttons never take the focus (Space would press them) *)
    b#!setFocusTraversable false;
    b#!setMaxWidth Float.max_float;
    b#!setOnAction (EventHandler.of_fun (fun _ -> on_key key));
    buttons := (caption, b) :: !buttons;
    b
  in
  let fn_grid = grid functions button and key_grid = grid keypad button in
  let angle = List.assoc "DEG" !buttons in
  (* layout: memory indicator, display and status on top; function grid | keypad; history *)
  let display_box = [%jvm VBox.create 2.0] in
  ignore ((display_box#!getStyleClass ())#!add [%jvm JString.create "display-box"]);
  display#!Label.setMaxWidth Float.max_float;
  display#!Label.setAlignment Javafx.Geometry.Pos.center_right;
  (* a long expression keeps its end visible: "...+sin(30)" *)
  display#!Label.setTextOverrun Javafx.Scene.Control.OverrunStyle.leading_ellipsis;
  add_all display_box [ node memory; node display; node status ];
  let pads = [%jvm HBox.create 14.0] in
  add_all pads [ node fn_grid; node key_grid ];
  let left = [%jvm VBox.create 10.0] in
  add_all left [ node display_box; node pads ];
  let title = label "history-title" in
  title#!Label.setText "History (click to edit)";
  let right = [%jvm VBox.create 6.0] in
  add_all right [ node title; node history ];
  [%jvm VBox.setVgrow (node history) Priority.always];
  let root = [%jvm BorderPane.create ()] in
  root#!setPadding [%jvm Javafx.Geometry.Insets.create 14.0];
  root#!setCenter (node left);
  root#!setRight (node right);
  [%jvm BorderPane.setMargin (node right) [%jvm Javafx.Geometry.Insets.create 0.0 0.0 0.0 14.0]];
  let scene = [%jvm Scene.create root] in
  (* the stylesheet as a data: URL (JavaFX 17+), so the example needs no resource files *)
  let encoder = [%jvm Base64.getEncoder ()] in
  let encoded = encoder#!Encoder.encodeToString (Jvm.Array.of_bytes (Bytes.of_string css)) in
  ignore ((scene#!getStylesheets ())#!add [%jvm JString.create (("data:text/css;base64," ^ encoded) : string)]);
  let ui = { session; stage; scene; display; status; memory; angle; history; buttons = !buttons } in
  ui_ref := Some ui;
  (* keyboard: digits, operators, letters (sin...), Enter/=, Backspace, Escape *)
  scene#!setOnKeyTyped (EventHandler.of_fun (fun (ev : KeyEvent.t) ->
    match Session.key_of_typed (ev#!getCharacter ()) with
    | Some key -> press ui key; ev#!consume ()
    | None -> ()));
  (* clicking a history entry puts its expression back into the display *)
  history#!setOnMouseClicked (EventHandler.of_fun (fun _ ->
    let i = (history#!getSelectionModel ())#!SelectionModel.getSelectedIndex () in
    match if i < 0 then None else List.nth_opt (Session.history session) i with
    | Some e -> Session.recall session e; refresh ui
    | None -> ()));
  stage#!setTitle "OCaml scientific calculator";
  stage#!setScene scene;
  refresh ui;
  ui

let button ui caption = List.assoc caption ui.buttons
let display_text ui = ui.display#!Label.getText ()
let status_text ui = ui.status#!Label.getText ()
