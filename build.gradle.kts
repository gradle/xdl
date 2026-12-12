// The root project, which holds no code. It applies `base` for the lifecycle tasks at the root. A build that includes
// this one can depend on a task of this root project, such as `:check`, which then has to exist.
plugins {
    id("base")
}
