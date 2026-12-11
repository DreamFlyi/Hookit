package com.x.urt.items.post

class PostModel(val entry: String, val action: Any? = null, val body: String = "")
class Action(val value: String, var next: Action? = null)
