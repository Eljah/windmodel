/**
 * Copyright (c) 2010, nkliuyueming@gmail.com. All rights reserved.
 * 
 * 
 */
package edu.uta.futureye.function.operator;


import edu.uta.futureye.algebra.intf.Vector;
import edu.uta.futureye.function.VariableArray;
import edu.uta.futureye.function.basic.Vector2MathFunc;
import edu.uta.futureye.function.intf.MathFunc;
import edu.uta.futureye.lib.assembler.AssembleParam;
import org.apache.bcel.generic.*;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.Map;

public class FDiv extends FBinaryOp {
	public FDiv(MathFunc left, MathFunc right) {
		super(left, right);
	}

	@Override
	public double apply(double... args) {

		System.out.println("FDiv apply() called with:");
		System.out.println("Numerator: " + this.arg1.getClass().getSimpleName());
		System.out.println("Denominator: " + this.arg2.getClass().getSimpleName());
		return arg1.apply(args) / arg2.apply(args);
	}
	
	
	@Override
	public double apply(AssembleParam ap, double... args) {

		System.out.println("FDiv apply() called with:");
		System.out.println("Numerator: " + this.arg1.getClass().getSimpleName());
		System.out.println("Denominator: " + this.arg2.getClass().getSimpleName());

		System.out.println("FDiv apply() called with:");
		System.out.println("Numerator: " + arg1.getClass().getSimpleName());
		System.out.println("Denominator: " + arg2.getClass().getSimpleName());

		if (arg1 instanceof Vector2MathFunc) {
			Vector2MathFunc vecFunc = (Vector2MathFunc) arg1;
			Vector vec = vecFunc.getVector();
			System.out.println("Numerator Vector2MathFunc vector size: " + vec.getDim());
			System.out.println("Numerator Vector2MathFunc contents: " + vec);
		}

		return arg1.apply(ap,args) / arg2.apply(ap, args);
	}
	
	@Override
	public double[] applyAll(VariableArray v, Map<Object,Object> cache) {
		int len = v.length();
		double[] la = arg1.applyAll(v,cache);
		double[] ra = arg2.applyAll(v,cache);
		for(int i=0;i<len;i++) {
			la[i] /= ra[i];
		}
		return la;
	}
	
	@Override
	public MathFunc diff(String varName) {
//		return arg1.diff(varName).M(arg2).S(arg1.M(arg2.diff(varName)))
//				.D(arg2.M(arg2)).setVarNames(this.getVarNames());
		return arg1.diff(varName).M(arg2).S(arg1.M(arg2.diff(varName)))
				.D(arg2.M(arg2));
	}
	
	@Override
	public int getOpOrder() {
		return OP_ORDER2;
	}
	
	@Override
	public String getExpr() {
		StringBuilder sb = new StringBuilder();
		if(arg1.getOpOrder() > OP_ORDER2)
			sb.append("(").append(arg1.getExpr()).append(")");
		else
			sb.append(arg1.getExpr());
		sb.append("/");
		if(arg2.getOpOrder() >= OP_ORDER2) //!!!
			sb.append("(").append(arg2.getExpr()).append(")");
		else
			sb.append(arg2.getExpr());
		return sb.toString();
	}

	@Override
	public InstructionHandle bytecodeGen(String clsName, MethodGen mg,
			ConstantPoolGen cp, InstructionFactory factory,
			InstructionList il, Map<String, Integer> argsMap, int argsStartPos, 
			Map<MathFunc, Integer> funcRefsMap) {
		arg1.bytecodeGen(clsName, mg, cp, factory, il, argsMap, argsStartPos, funcRefsMap);
		arg2.bytecodeGen(clsName, mg, cp, factory, il, argsMap, argsStartPos, funcRefsMap);
		return il.append(InstructionConstants.DDIV);
	}
	
	@Override
	public void bytecodeGen(MethodVisitor mv, Map<String, Integer> argsMap,
			int argsStartPos, Map<MathFunc, Integer> funcRefsMap, String clsName) {
		if (this.compileToStaticField && this.isCompiledToStaticFiled) {
			mv.visitFieldInsn(Opcodes.GETSTATIC, this.genClassName, this.staticFieldName, "D");
		} else {
			arg1.bytecodeGen(mv, argsMap, argsStartPos, funcRefsMap, clsName);
			arg2.bytecodeGen(mv, argsMap, argsStartPos, funcRefsMap, clsName);
			mv.visitInsn(Opcodes.DDIV);
		}
	}

	@Override
	public String toString() {
		return "FDiv{}";
	}
}
