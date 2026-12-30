local function path_under_cursor(view)
    local e = view:entry(view.cursor.pos)
    return e.location .. "/" .. e.name, e.isdir
end

local function vim_escape(path)
    return (path:gsub("([\\ ])", "\\%1"))
end

local function diff()
    local left, left_is_dir = path_under_cursor(vifm.currview())
    local right, right_is_dir = path_under_cursor(vifm.otherview())

    if left_is_dir ~= right_is_dir then
        vifm.sb.error("diffVim: can't compare a file with a directory")
        return
    end

    local mode = left_is_dir and "dir" or "file"
	local command = string.format("+CodeDiff --exit-on-close %s %s %s", mode, vim_escape(left), vim_escape(right))

    vifm.run { cmd = "nvim " .. vifm.escape(command) }
end

vifm.cmds.add {
    name = "diffVim",
    description = "diff the items under both cursors",
    handler = diff,
}

return {}
