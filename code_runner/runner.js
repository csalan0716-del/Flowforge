
const fs = require("fs");

try {
    const input = fs.readFileSync(0, "utf8");
    const data = JSON.parse(input);

    const userCode = data.code;
    const inputData = data.input;
    const nodes = data.nodes;

    if (typeof userCode !== "string") {
        throw new Error("Code must be a string.");
    }

    const executeCode = new Function("input", "nodes", `
    "use strict";
    ${userCode}
`);

    const result = executeCode(inputData, nodes);

    console.log(JSON.stringify({
        success: true,
        result: result ?? null
    }));

} catch (error) {
    console.log(JSON.stringify({
        success: false,
        error: error.message
    }));

    process.exitCode = 1;
}
