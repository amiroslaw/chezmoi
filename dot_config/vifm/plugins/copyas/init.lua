local order = { "path", "name", "dir", "markdown", "asciidoc" }

local formats = {
    path = function(e) return e.location .. "/" .. e.name end,
    name = function(e) return e.name end,
    dir  = function(e) return e.location end,
    markdown = function(e)
        return string.format("[%s](<%s/%s>)", e.name, e.location, e.name)
    end,
    asciidoc = function(e)
        local label = e.name:gsub("%]", "\\]")
        return string.format("file://%s/%s[%s]", e.location, e.name, label) -- paht is ok but nvim doesn't open it
    end,
}

local function clipboard_command()
    if vifm.executable("pbcopy") then return "pbcopy" end
    if vifm.executable("wl-copy") then return "wl-copy" end
    if vifm.executable("xclip") then return "xclip -selection clipboard" end
    if vifm.executable("clip") then return "clip" end
end

local function entries()
    local view = vifm.currview()
    local list = {}
    for e in view:selected() do
        table.insert(list, e)
    end
    if #list == 0 then
        table.insert(list, view:entry(view.cursor.pos))
    end
    return list
end

local function pick_format()
    local input, output = os.tmpname(), os.tmpname()

    local f = assert(io.open(input, "w"))
    f:write(table.concat(order, "\n"), "\n")
    f:close()

    vifm.run {
        cmd = string.format("fzf --prompt=%s < %s > %s",
            vifm.escape("Copy as> "), vifm.escape(input), vifm.escape(output)),
        pause = "never",
    }

    local result = assert(io.open(output, "r"))
    local choice = result:read("l")
    result:close()

    vifm.fs.rm(input)
    vifm.fs.rm(output)
    return choice
end

local function copy_as(info)
    if not info.argv[1] and not vifm.executable("fzf") then
        vifm.sb.error("copyas: fzf not found")
        return
    end

    local choice = info.argv[1] or pick_format()
    if not choice then return end

    local format = formats[choice]
    if not format then
        vifm.sb.error("copyas: unknown format " .. choice)
        return
    end

    local cmd = clipboard_command()
    if not cmd then
        vifm.sb.error("copyas: no clipboard tool found")
        return
    end

    local lines = {}
    for _, e in ipairs(entries()) do
        table.insert(lines, format(e))
    end

    local job = vifm.startjob { cmd = cmd, iomode = "w" }
    local input = job:stdin()
    input:write(table.concat(lines, "\n"))
    input:close()

    vifm.sb.info("Sent " .. #lines .. " item(s) to the clipboard")
end

local function complete(info)
    local matches = {}
    for _, name in ipairs(order) do
        if name:sub(1, #info.arg) == info.arg then
            table.insert(matches, name)
        end
    end
    return { matches = matches }
end

vifm.cmds.add {
    name = "copyas",
    description = "copy path, name, directory or a link",
    handler = copy_as,
    complete = complete,
    minargs = 0,
    maxargs = 1,
}

return {}
