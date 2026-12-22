(* Port of Are We Fast Yet's Bounce (benchmarks/Java/src/Bounce.java; based on the SOM class
   library, MIT License, see ../LICENSE). *)

type ball = { mutable x : int; mutable y : int; mutable x_vel : int; mutable y_vel : int }

let create_ball random =
  let x = Som.Random.next random mod 500 in
  let y = Som.Random.next random mod 500 in
  let x_vel = (Som.Random.next random mod 300) - 150 in
  let y_vel = (Som.Random.next random mod 300) - 150 in
  { x; y; x_vel; y_vel }

let bounce ball =
  let x_limit = 500 and y_limit = 500 in
  let bounced = ref false in
  ball.x <- ball.x + ball.x_vel;
  ball.y <- ball.y + ball.y_vel;
  if ball.x > x_limit then begin
    ball.x <- x_limit;
    ball.x_vel <- 0 - abs ball.x_vel;
    bounced := true
  end;
  if ball.x < 0 then begin
    ball.x <- 0;
    ball.x_vel <- abs ball.x_vel;
    bounced := true
  end;
  if ball.y > y_limit then begin
    ball.y <- y_limit;
    ball.y_vel <- 0 - abs ball.y_vel;
    bounced := true
  end;
  if ball.y < 0 then begin
    ball.y <- 0;
    ball.y_vel <- abs ball.y_vel;
    bounced := true
  end;
  !bounced

let benchmark () =
  let random = Som.Random.create () in
  let ball_count = 100 in
  let bounces = ref 0 in
  let balls = Array.init ball_count (fun _ -> create_ball random) in
  for _ = 0 to 49 do
    Array.iter (fun ball -> if bounce ball then incr bounces) balls
  done;
  !bounces

let make () = Benchmark.make ~benchmark ~verify_result:(fun result -> result = 1331)
